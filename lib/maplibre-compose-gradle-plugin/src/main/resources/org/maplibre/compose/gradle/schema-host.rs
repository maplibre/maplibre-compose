// Loads a compiled MapLibre plugin shared library, invokes its C ABI entry point with a recording
// host, and writes the registered layer descriptors as `{"layers":[...]}` to the output path.
//
// Zero external dependencies: built offline via Cargo by DumpPluginSchemaTask.

use std::collections::HashMap;
use std::ffi::{CString, OsStr, c_char, c_void};
use std::fs;
use std::mem::{offset_of, size_of, transmute};
use std::path::PathBuf;
use std::ptr;
use std::slice;

const ABI_VERSION: u32 = 1;
const DIAGNOSTIC_MESSAGE_CAPACITY: usize = 4096;

const STATUS_OK: i32 = 0;
const STATUS_UNSUPPORTED: i32 = -4;
const STATUS_NATIVE_ERROR: i32 = -5;

const HOST_OP_REGISTER_LAYER: u32 = 0x0001;
// `maplibre_plugin_abi.h` reserves 0x0001..=0x000f for registration ops, which all share the
// same request/reply contract (return a fresh u64 handle and release any registered user data).
// Matching the band avoids coupling schema-host to individual non-layer registration opcodes.
const HOST_OP_REGISTER_MIN: u32 = 0x0001;
const HOST_OP_REGISTER_MAX: u32 = 0x000f;
const HOST_OP_CLOCK_NOW_NS: u32 = 0x0010;
const HOST_OP_PROGRAM_CREATE: u32 = 0x0101;
const HOST_OP_PROGRAM_RELEASE: u32 = 0x0102;
const HOST_OP_PROGRAM_BUFFER_ID: u32 = 0x0103;
const HOST_OP_PROGRAM_TEXTURE_SLOT: u32 = 0x0104;
const HOST_OP_GROUND_HEIGHTS_CREATE: u32 = 0x0105;
const HOST_OP_GROUND_HEIGHTS_RELEASE: u32 = 0x0106;

#[repr(C)]
#[derive(Clone, Copy)]
struct BufferView {
    data: *const c_void,
    size: usize,
}

impl BufferView {
    const EMPTY: Self = Self { data: ptr::null(), size: 0 };

    fn from_slice(bytes: &[u8]) -> Self {
        if bytes.is_empty() {
            Self::EMPTY
        } else {
            Self { data: bytes.as_ptr().cast(), size: bytes.len() }
        }
    }

    unsafe fn as_bytes<'a>(self) -> &'a [u8] {
        if self.data.is_null() || self.size == 0 {
            &[]
        } else {
            unsafe { slice::from_raw_parts(self.data.cast::<u8>(), self.size) }
        }
    }
}

#[repr(C)]
struct Diagnostic {
    size: u32,
    message: [c_char; DIAGNOSTIC_MESSAGE_CAPACITY],
}

impl Diagnostic {
    fn new() -> Self {
        Self { size: size_of::<Self>() as u32, message: [0; DIAGNOSTIC_MESSAGE_CAPACITY] }
    }

    fn message_string(&self) -> String {
        let len = self.message.iter().position(|&b| b == 0).unwrap_or(self.message.len());
        let bytes: Vec<u8> = self.message[..len].iter().map(|&b| b as u8).collect();
        String::from_utf8_lossy(&bytes).into_owned()
    }
}

type UserDataReleaseFn = Option<unsafe extern "C" fn(*mut c_void)>;
type ReplyWriteFn = Option<unsafe extern "C" fn(*mut c_void, BufferView, BufferView) -> i32>;
type HostCallFn = Option<
    unsafe extern "C" fn(
        *mut c_void,
        u32,
        u64,
        BufferView,
        BufferView,
        *const ReplyWriter,
        *mut Diagnostic,
    ) -> i32,
>;
type PluginEntryFn =
    unsafe extern "C" fn(*const PluginHost, *mut c_void, BufferView, *mut Diagnostic) -> i32;

#[repr(C)]
struct ReplyWriter {
    context: *mut c_void,
    write: ReplyWriteFn,
}

#[repr(C)]
struct PluginHost {
    size: u32,
    abi_version: u32,
    context: *mut c_void,
    call: HostCallFn,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct RegistrationCallbacks {
    size: u32,
    flags: u32,
    invoke: Option<unsafe extern "C" fn()>,
    user_data: *mut c_void,
    release_user_data: UserDataReleaseFn,
}

struct HostState {
    next_id: u64,
    layers: Vec<String>,
    releases: Vec<(UserDataReleaseFn, *mut c_void)>,
    slots: HashMap<(u64, u32, Vec<u8>), u32>,
    slot_counts: HashMap<(u64, u32), u32>,
}

/// Writes `text` into `out_diagnostic` respecting the caller's declared `size` field without
/// creating a Rust reference to potentially shorter or uninitialized message bytes.
unsafe fn write_diagnostic(out_diagnostic: *mut Diagnostic, text: &str) {
    if out_diagnostic.is_null() {
        return;
    }
    let offset = offset_of!(Diagnostic, message);
    let size = unsafe { ptr::read(ptr::addr_of!((*out_diagnostic).size)) } as usize;
    if size <= offset {
        return;
    }
    let capacity = (size - offset).min(DIAGNOSTIC_MESSAGE_CAPACITY);
    let mut length = text.len().min(capacity - 1);
    while !text.is_char_boundary(length) {
        length -= 1;
    }
    unsafe {
        let out = ptr::addr_of_mut!((*out_diagnostic).message).cast::<u8>();
        ptr::copy_nonoverlapping(text.as_ptr(), out, length);
        *out.add(length) = 0;
    }
}

/// Encodes an unsigned 32-bit integer as LEB128 varint (postcard / `mln_wire` format).
fn encode_varint_u32(mut value: u32, buf: &mut [u8; 5]) -> &[u8] {
    let mut len = 0;
    loop {
        let mut byte = (value & 0x7f) as u8;
        value >>= 7;
        if value != 0 {
            byte |= 0x80;
        }
        buf[len] = byte;
        len += 1;
        if value == 0 {
            break;
        }
    }
    &buf[..len]
}

unsafe fn send_reply(out_reply: *const ReplyWriter, bytes: &[u8]) -> i32 {
    if out_reply.is_null() {
        return STATUS_OK;
    }
    let writer = unsafe { &*out_reply };
    match writer.write {
        Some(write) => unsafe { write(writer.context, BufferView::from_slice(bytes), BufferView::EMPTY) },
        None => STATUS_OK,
    }
}

unsafe extern "C" fn host_call(
    host_context: *mut c_void,
    opcode: u32,
    handle: u64,
    request: BufferView,
    payload: BufferView,
    out_reply: *const ReplyWriter,
    out_diagnostic: *mut Diagnostic,
) -> i32 {
    let state_ptr = host_context.cast::<HostState>();
    match opcode {
        HOST_OP_REGISTER_MIN..=HOST_OP_REGISTER_MAX => {
            let layer_json = if opcode == HOST_OP_REGISTER_LAYER {
                let bytes = unsafe { request.as_bytes() };
                match std::str::from_utf8(bytes) {
                    Ok(json) => Some(json.to_owned()),
                    Err(err) => {
                        unsafe {
                            write_diagnostic(
                                out_diagnostic,
                                &format!("layer descriptor is not valid UTF-8: {err}"),
                            );
                        }
                        return STATUS_NATIVE_ERROR;
                    }
                }
            } else {
                None
            };
            // Reserve a unique ID and drop the mutable borrow before invoking `out_reply`,
            // so a re-entrant reply writer cannot alias `HostState` or collide on IDs.
            let id = {
                let state = unsafe { &mut *state_ptr };
                state.next_id += 1;
                state.next_id
            };
            let status = unsafe { send_reply(out_reply, &id.to_le_bytes()) };
            if status != STATUS_OK {
                // Reply failed: ABI leaves ownership of registration callbacks with the plugin.
                return status;
            }
            let state = unsafe { &mut *state_ptr };
            if let Some(json) = layer_json {
                state.layers.push(json);
            }
            if !payload.data.is_null() && payload.size >= size_of::<RegistrationCallbacks>() {
                let callbacks =
                    unsafe { ptr::read_unaligned(payload.data.cast::<RegistrationCallbacks>()) };
                state.releases.push((callbacks.release_user_data, callbacks.user_data));
            }
            STATUS_OK
        }
        HOST_OP_CLOCK_NOW_NS => unsafe { send_reply(out_reply, &0i64.to_le_bytes()) },
        HOST_OP_PROGRAM_CREATE | HOST_OP_GROUND_HEIGHTS_CREATE => {
            let id = {
                let state = unsafe { &mut *state_ptr };
                state.next_id += 1;
                state.next_id
            };
            unsafe { send_reply(out_reply, &id.to_le_bytes()) }
        }
        HOST_OP_PROGRAM_RELEASE | HOST_OP_GROUND_HEIGHTS_RELEASE => STATUS_OK,
        HOST_OP_PROGRAM_BUFFER_ID | HOST_OP_PROGRAM_TEXTURE_SLOT => {
            let req_bytes = unsafe { request.as_bytes() }.to_vec();
            let slot_id = {
                let state = unsafe { &mut *state_ptr };
                *state.slots.entry((handle, opcode, req_bytes)).or_insert_with(|| {
                    let next = state.slot_counts.entry((handle, opcode)).or_insert(0);
                    let assigned = *next;
                    *next += 1;
                    assigned
                })
            };
            let mut varint = [0u8; 5];
            let encoded = encode_varint_u32(slot_id, &mut varint);
            unsafe { send_reply(out_reply, encoded) }
        }
        _ => {
            unsafe {
                write_diagnostic(
                    out_diagnostic,
                    &format!("unsupported host opcode 0x{opcode:04x} during plugin schema dump"),
                );
            }
            STATUS_UNSUPPORTED
        }
    }
}

#[cfg(unix)]
fn load_entry_symbol(library_path: &OsStr, symbol: &str) -> Result<PluginEntryFn, String> {
    use std::ffi::{CStr, c_int};
    use std::os::unix::ffi::OsStrExt;

    const RTLD_LAZY: c_int = 1;

    #[cfg_attr(target_os = "linux", link(name = "dl"))]
    extern "C" {
        fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
        fn dlerror() -> *const c_char;
    }

    let c_path = CString::new(library_path.as_bytes())
        .map_err(|_| format!("library path contains an interior NUL byte: {library_path:?}"))?;
    let c_symbol = CString::new(symbol)
        .map_err(|_| format!("entry symbol contains an interior NUL byte: {symbol:?}"))?;

    unsafe {
        let handle = dlopen(c_path.as_ptr(), RTLD_LAZY);
        if handle.is_null() {
            let err = dlerror();
            let detail = if err.is_null() {
                "unknown dlopen error".to_owned()
            } else {
                CStr::from_ptr(err).to_string_lossy().into_owned()
            };
            return Err(format!(
                "could not load plugin library '{}': {detail}",
                library_path.to_string_lossy()
            ));
        }
        let ptr = dlsym(handle, c_symbol.as_ptr());
        if ptr.is_null() {
            let err = dlerror();
            let detail = if err.is_null() {
                "symbol not found".to_owned()
            } else {
                CStr::from_ptr(err).to_string_lossy().into_owned()
            };
            return Err(format!(
                "plugin library '{}' does not export entry symbol '{symbol}': {detail}",
                library_path.to_string_lossy()
            ));
        }
        Ok(transmute::<*mut c_void, PluginEntryFn>(ptr))
    }
}

#[cfg(windows)]
fn load_entry_symbol(library_path: &OsStr, symbol: &str) -> Result<PluginEntryFn, String> {
    use std::os::windows::ffi::OsStrExt;

    #[link(name = "kernel32")]
    extern "system" {
        fn LoadLibraryW(lp_lib_file_name: *const u16) -> *mut c_void;
        fn GetProcAddress(h_module: *mut c_void, lp_proc_name: *const c_char) -> *const c_void;
        fn GetLastError() -> u32;
    }

    let wide_path: Vec<u16> = library_path.encode_wide().chain(Some(0)).collect();
    let c_symbol = CString::new(symbol)
        .map_err(|_| format!("entry symbol contains an interior NUL byte: {symbol:?}"))?;

    unsafe {
        let handle = LoadLibraryW(wide_path.as_ptr());
        if handle.is_null() {
            let code = GetLastError();
            return Err(format!(
                "could not load plugin library '{}': Windows error {code}",
                library_path.to_string_lossy()
            ));
        }
        let ptr = GetProcAddress(handle, c_symbol.as_ptr());
        if ptr.is_null() {
            let code = GetLastError();
            return Err(format!(
                "plugin library '{}' does not export entry symbol '{symbol}': Windows error {code}",
                library_path.to_string_lossy()
            ));
        }
        Ok(transmute::<*const c_void, PluginEntryFn>(ptr))
    }
}

fn main() {
    let mut args = std::env::args_os();
    let _exe = args.next();
    let (library_path, symbol, output_path) = match (
        args.next(),
        args.next().and_then(|s| s.into_string().ok()),
        args.next().map(PathBuf::from),
    ) {
        (Some(lib), Some(sym), Some(out)) => (lib, sym, out),
        _ => {
            eprintln!("usage: schema-host <library-path> <entry-symbol> <output-path>");
            std::process::exit(2);
        }
    };

    let entry = match load_entry_symbol(&library_path, &symbol) {
        Ok(entry) => entry,
        Err(err) => {
            eprintln!("{err}");
            std::process::exit(1);
        }
    };

    let state_ptr = Box::into_raw(Box::new(HostState {
        next_id: 0,
        layers: Vec::new(),
        releases: Vec::new(),
        slots: HashMap::new(),
        slot_counts: HashMap::new(),
    }));
    let host = PluginHost {
        size: size_of::<PluginHost>() as u32,
        abi_version: ABI_VERSION,
        context: state_ptr.cast(),
        call: Some(host_call),
    };
    let mut diagnostic = Diagnostic::new();
    let status = unsafe { entry(&host, ptr::null_mut(), BufferView::EMPTY, &mut diagnostic) };

    let releases = unsafe { std::mem::take(&mut (*state_ptr).releases) };
    for (release, user_data) in releases {
        if let Some(release_fn) = release {
            unsafe { release_fn(user_data) };
        }
    }
    let state = unsafe { Box::from_raw(state_ptr) };

    if status != STATUS_OK {
        let message = diagnostic.message_string();
        if message.is_empty() {
            eprintln!("plugin entry symbol '{symbol}' failed with status {status}");
        } else {
            eprintln!("plugin entry symbol '{symbol}' failed (status {status}): {message}");
        }
        std::process::exit(1);
    }

    let json = format!("{{\"layers\":[{}]}}\n", state.layers.join(","));
    if let Err(err) = fs::write(&output_path, json) {
        eprintln!("could not write schema output '{}': {err}", output_path.display());
        std::process::exit(1);
    }
}
