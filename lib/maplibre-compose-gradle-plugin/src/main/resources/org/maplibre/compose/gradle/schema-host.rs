// Loads a compiled MapLibre plugin shared library, invokes its C ABI entry point with a recording
// host, and writes the registered layer descriptors as `{"layers":[...]}` to the output path.
//
// DumpPluginSchemaTask builds it against the `mln-rs-plugin-abi` crate that the plugin itself
// resolved, so both sides of the call always speak the same ABI.

use std::collections::HashMap;
use std::ffi::{CString, OsStr, c_char, c_void};
use std::fs;
use std::mem::{offset_of, size_of, transmute};
use std::path::PathBuf;
use std::ptr;
use std::slice;

use mln_plugin_abi::raw::{
    BufferView, DIAGNOSTIC_MESSAGE_CAPACITY, Diagnostic, PluginHost, RegistrationCallbacks,
    ReplyWriter, STATUS_INVALID_ARGUMENT, STATUS_OK, STATUS_UNSUPPORTED, UserDataReleaseFn,
};
use mln_plugin_abi::wire::{
    WireLayerDesc, WireLayerInput, WirePropertyDefault, WirePropertyDesc, WirePropertyScope,
};
use mln_plugin_abi::{ABI_VERSION, HostOp, decode_wire, encode_wire};

type PluginEntryFn = unsafe extern "C" fn(
    *const PluginHost,
    *mut c_void,
    BufferView,
    *mut Diagnostic,
) -> i32;

unsafe fn bytes_of<'a>(view: BufferView) -> &'a [u8] {
    if view.data.is_null() || view.size == 0 {
        &[]
    } else {
        unsafe { slice::from_raw_parts(view.data.cast::<u8>(), view.size) }
    }
}

fn message_of(diagnostic: &Diagnostic) -> String {
    let bytes: Vec<u8> =
        diagnostic.message.iter().take_while(|&&b| b != 0).map(|&b| b as u8).collect();
    String::from_utf8_lossy(&bytes).into_owned()
}

fn json_string(text: &str) -> String {
    let mut out = String::from("\"");
    for c in text.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if u32::from(c) < 0x20 => out.push_str(&format!("\\u{:04x}", u32::from(c))),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn layer_json(layer: &WireLayerDesc) -> String {
    let input = match layer.input {
        WireLayerInput::Frame => "frame",
        WireLayerInput::ViewportTiles => "viewport_tiles",
        WireLayerInput::GeometryTiles => "geometry_tiles",
        WireLayerInput::GeometryData => "geometry_data",
        WireLayerInput::RasterTiles => "raster_tiles",
        WireLayerInput::RasterDemTiles => "raster_dem_tiles",
        WireLayerInput::SourceTiles => "source_tiles",
    };
    let properties: Vec<String> = layer.properties.iter().map(property_json).collect();
    format!(
        r#"{{"name":{},"input":"{input}","properties":[{}]}}"#,
        json_string(&layer.name),
        properties.join(","),
    )
}

fn property_json(property: &WirePropertyDesc) -> String {
    let scope = match property.scope {
        WirePropertyScope::Paint => "paint",
        WirePropertyScope::Layout => "layout",
    };
    format!(
        r#"{{"name":{},"scope":"{scope}","data_driven":{},"transitions":{},"default":{}}}"#,
        json_string(&property.name),
        property.data_driven,
        property.effective_transitions(),
        default_json(&property.default),
    )
}

fn default_json(default: &WirePropertyDefault) -> String {
    match default {
        WirePropertyDefault::Float { value } => format!(r#"{{"type":"float","value":{value}}}"#),
        WirePropertyDefault::Bool { value } => format!(r#"{{"type":"bool","value":{value}}}"#),
        WirePropertyDefault::Color { r, g, b, a, none } => {
            format!(r#"{{"type":"color","r":{r},"g":{g},"b":{b},"a":{a},"none":{none}}}"#)
        }
        WirePropertyDefault::Vec2 { x, y } => format!(r#"{{"type":"vec2","x":{x},"y":{y}}}"#),
        WirePropertyDefault::LatLng { latitude, longitude } => {
            format!(r#"{{"type":"lat_lng","latitude":{latitude},"longitude":{longitude}}}"#)
        }
        WirePropertyDefault::RotationDegrees { value } => {
            format!(r#"{{"type":"rotation_degrees","value":{value}}}"#)
        }
        WirePropertyDefault::String { value } => {
            format!(r#"{{"type":"string","value":{}}}"#, json_string(value))
        }
        WirePropertyDefault::Enum { variants, default_index } => {
            let variants: Vec<String> = variants.iter().map(|v| json_string(v)).collect();
            let variants = variants.join(",");
            format!(r#"{{"type":"enum","variants":[{variants}],"default_index":{default_index}}}"#)
        }
        WirePropertyDefault::Resource { default_url, .. } => {
            format!(r#"{{"type":"resource","default_url":{}}}"#, json_string(default_url))
        }
        WirePropertyDefault::Map { value } => {
            format!(r#"{{"type":"map","value":{}}}"#, default_json(value))
        }
    }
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
    match HostOp::from_u32(opcode) {
        Some(
            op @ (HostOp::RegisterLayer
            | HostOp::RegisterExpression
            | HostOp::RegisterProjection
            | HostOp::RegisterMember
            | HostOp::RegisterFeatureTransform
            | HostOp::RegisterSprite),
        ) => {
            let layer_json = if op == HostOp::RegisterLayer {
                match decode_wire::<WireLayerDesc>(unsafe { bytes_of(request) }) {
                    Ok(layer) => Some(layer_json(&layer)),
                    Err(err) => {
                        unsafe {
                            write_diagnostic(
                                out_diagnostic,
                                &format!("could not read a layer descriptor: {err}"),
                            );
                        }
                        return STATUS_INVALID_ARGUMENT;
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
        Some(HostOp::ClockNowNs) => unsafe { send_reply(out_reply, &0i64.to_le_bytes()) },
        Some(HostOp::ProgramCreate | HostOp::GroundHeightsCreate) => {
            let id = {
                let state = unsafe { &mut *state_ptr };
                state.next_id += 1;
                state.next_id
            };
            unsafe { send_reply(out_reply, &id.to_le_bytes()) }
        }
        Some(HostOp::ProgramRelease | HostOp::GroundHeightsRelease) => STATUS_OK,
        Some(HostOp::ProgramBufferId | HostOp::ProgramTextureSlot) => {
            let req_bytes = unsafe { bytes_of(request) }.to_vec();
            let slot_id = {
                let state = unsafe { &mut *state_ptr };
                *state.slots.entry((handle, opcode, req_bytes)).or_insert_with(|| {
                    let next = state.slot_counts.entry((handle, opcode)).or_insert(0);
                    let assigned = *next;
                    *next += 1;
                    assigned
                })
            };
            let reply = encode_wire(&slot_id).expect("an integer always encodes");
            unsafe { send_reply(out_reply, &reply) }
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
        let message = message_of(&diagnostic);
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
