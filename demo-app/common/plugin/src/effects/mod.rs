//! Map-anchored particles and screen-space shading driven by a shared animation clock.

mod program;

use mln_plugin::{
    DrawOptions, Draws, Error, EvaluateCx, EvaluatedLayer, Evaluation, Host, LatLng, LayerDesc,
    LayerInput, LayerInstance, LayerPlugin, PrepareCx, Program, PropertyDefault as Value,
    PropertyDesc as Property, RenderPasses, Result, TileId, View,
};
use std::f32::consts::TAU;

#[derive(Default)]
pub struct Plugin(Option<Program>);

const KINDS: &[&str] = &[
    "trail",
    "embers",
    "hearts",
    "fireworks",
    "atmosphere",
    "traffic",
    "aurora",
    "opal",
    "signal",
];
const ORIGIN: Value = Value::LatLng(LatLng::new(0.0, 0.0));
const PROPERTIES: &[Property] = &[
    Property::paint("effect-time", Value::Float(0.0)).with_transitions(false),
    Property::paint(
        "effect-kind",
        Value::Enum {
            variants: KINDS,
            default_index: 0,
        },
    )
    .with_transitions(false),
    Property::paint("effect-origin", ORIGIN).with_transitions(false),
    Property::paint("effect-target", ORIGIN).with_transitions(false),
];

impl LayerPlugin for Plugin {
    type Instance = Effects;

    fn desc(&self) -> LayerDesc<'_> {
        LayerDesc {
            properties: PROPERTIES,
            ..LayerDesc::new("org.maplibre.map-effects", LayerInput::Frame)
        }
    }

    fn init(&mut self, host: &Host<'_>) -> Result<()> {
        self.0 = Some(program::create(host)?);
        Ok(())
    }

    fn create_instance(&self, _: EvaluatedLayer<'_>) -> Result<Effects> {
        Ok(Effects {
            program: self
                .0
                .clone()
                .ok_or_else(|| Error::invalid_state("missing map effects program"))?,
            batch: program::Batch::default(),
        })
    }
}

pub struct Effects {
    program: Program,
    batch: program::Batch,
}

impl LayerInstance for Effects {
    type TileResources = ();

    fn evaluate(&mut self, _: EvaluateCx<'_>) -> Evaluation {
        Evaluation::passes(RenderPasses::TRANSLUCENT)
    }

    fn prepare(&mut self, cx: &mut PrepareCx<'_, ()>, draws: &mut Draws<'_>) {
        let _ = self.draw(cx, draws);
    }
}

// Positions are logical pixels, measured from the top left of the map.
fn project(view: View<'_>, at: LatLng) -> Option<[f32; 2]> {
    let (x, y) = view
        .world_from_lat_lng(view.lat_lng_near_center(at).ok()?)
        .ok()?;
    let tile = TileId::unwrapped(x.floor() as i32, 0, 0, 0);
    let p = view
        .project_tile_point(tile, (x - x.floor()) * 8192.0, y * 8192.0, 0.0)
        .ok()?;
    if p.occluded || p.signed_distance_from_camera <= 0.0 {
        return None;
    }
    let info = view.info();
    Some([
        (1.0 + p.clip_x) as f32 * info.width as f32 * 0.5,
        (1.0 - p.clip_y) as f32 * info.height as f32 * 0.5,
    ])
}

impl Effects {
    fn draw(&mut self, cx: &mut PrepareCx<'_, ()>, draws: &mut Draws<'_>) -> Result<()> {
        let layer = cx.evaluated();
        let view = cx.frame().view();
        let info = view.info();
        let t = layer.paint_f32(0)?;
        let batch = &mut self.batch;
        batch.clear();
        let origin = || project(view, layer.paint_lat_lng(2).ok()?);
        let target = || project(view, layer.paint_lat_lng(3).ok()?);
        match KINDS.get(layer.paint_enum(1)? as usize).copied() {
            Some("trail") => {
                if let (Some(head), Some(tail)) = (origin(), target()) {
                    batch.trail(head, tail, t);
                }
            }
            Some("embers") => {
                if let Some(at) = origin() {
                    batch.embers(at, t);
                }
            }
            Some(kind @ ("hearts" | "fireworks")) => {
                if (0.0..1.5).contains(&t)
                    && let Some(at) = origin()
                {
                    if kind == "hearts" {
                        batch.hearts(at, t);
                    } else {
                        batch.fireworks(at, t);
                    }
                }
            }
            Some(kind @ ("atmosphere" | "opal")) if info.is_globe && info.pitch_rad < 0.1 => {
                if let Some(at) = project(view, info.center) {
                    // At zero pitch the limb projects to a circle. Its angular radius
                    // is asin(planet radius / distance from the eye to the center).
                    let distance = 1.0 + view.eye_world()[2] / 6_371_008.8;
                    let radius = (info.camera_to_center_distance
                        / (distance * distance - 1.0).sqrt())
                        as f32;
                    let fade = (1.0 - info.pitch_rad * 10.0).min(4.0 - info.zoom) as f32;
                    if kind == "atmosphere" {
                        batch.atmosphere(at, radius, t, fade);
                    } else {
                        let lon = info.center.longitude.to_radians() as f32;
                        let lat = info.center.latitude.to_radians() as f32;
                        batch.sprite(at, radius, [t, lon, lat, fade], Shape::Opal);
                    }
                }
            }
            Some("traffic") => {
                if let (Some(start), Some(end)) = (origin(), target()) {
                    batch.traffic(start, end, t, info.zoom as f32);
                }
            }
            Some("aurora") => {
                // Extend the wash to the framebuffer edges. A bottom sheet shifts
                // the camera center up, so start the fade higher on compact screens.
                let height = info.height as f32;
                let bottom =
                    project(view, info.center).map_or(height, |[_, y]| (2.0 * y).min(height));
                let h = (height - bottom + 165.0) * 0.5;
                let w = info.width as f32 * 0.5;
                batch.sprite(
                    [w, height - h],
                    w,
                    [t, h, 2.0 * h / 165.0, 1.0],
                    Shape::Aurora,
                );
            }
            Some("signal") => {
                let start = layer.paint_lat_lng(2)?;
                let end = layer.paint_lat_lng(3)?;
                batch.signal(view, start, end, t);
            }
            _ => {}
        }
        if let Some(mesh) = batch.upload(cx, &self.program)? {
            draws.main().push(
                mesh,
                DrawOptions {
                    depth: mln_plugin::DepthMode::Off,
                    ..Default::default()
                },
                &[],
            )?;
        }
        Ok(())
    }
}

// Shape numbers correspond to the branches in the fragment shaders.
enum Shape {
    Dot,
    Star,
    Halo,
    Atmosphere,
    Heart,
    Aurora,
    Opal,
    Glow,
}

impl program::Batch {
    fn atmosphere(&mut self, [x, y]: [f32; 2], radius: f32, t: f32, fade: f32) {
        self.sprite(
            [x, y],
            radius * 1.25,
            [t, 0.0, 0.0, fade],
            Shape::Atmosphere,
        );
        // Specular starbursts travel along the limb at different speeds.
        for i in 0..10 {
            let phase = i as f32 * 2.4;
            let angle = phase + t * (0.07 + 0.04 * phase.sin());
            let shine = (phase + t * 1.7).cos().max(0.0).powi(8);
            let point = [x + radius * angle.cos(), y + radius * angle.sin()];
            self.sprite(
                point,
                21.0,
                [0.77, 1.0, 0.99, shine * fade * 0.75],
                Shape::Glow,
            );
            self.sprite(
                point,
                3.0 + 10.0 * shine,
                [1.0, 1.0, 1.0, shine * fade],
                Shape::Star,
            );
        }
    }

    // A pulse travels along the same transatlantic link as the line layer.
    fn signal(&mut self, view: View<'_>, from: LatLng, to: LatLng, t: f32) {
        for endpoint in [from, to] {
            if let Some(at) = project(view, endpoint) {
                self.sprite(at, 21.0, [0.0, 0.95, 1.0, 0.75], Shape::Glow);
                self.sprite(at, 8.0, [0.02, 0.11, 0.22, 1.0], Shape::Dot);
                self.sprite(at, 5.0, [0.9, 1.0, 1.0, 1.0], Shape::Dot);
            }
        }
        for i in 0..18 {
            let f = f64::from((t * 0.32 + 1.0 - i as f32 * 0.009).fract());
            let at = LatLng::new(
                from.latitude + (to.latitude - from.latitude) * f,
                from.longitude + (to.longitude - from.longitude) * f,
            );
            if let Some(pos) = project(view, at) {
                let a = 1.0 - i as f32 / 18.0;
                self.sprite(pos, 17.0 * a, [0.0, 0.94, 1.0, 0.45 * a], Shape::Glow);
                self.sprite(pos, 3.8 * a, [0.94, 1.0, 1.0, a], Shape::Dot);
                if i == 0 {
                    self.sprite(pos, 12.0, [1.0; 4], Shape::Star);
                }
            }
        }
    }

    fn trail(&mut self, [x, y]: [f32; 2], tail: [f32; 2], t: f32) {
        let [dx, dy] = [tail[0] - x, tail[1] - y];
        let length = dx.hypot(dy).max(0.01);
        let (u, v) = (dx / length, dy / length);
        let phase = (t * 0.68).fract();
        self.sprite([x, y], 54.0, [t, 0.0, 0.0, 0.44], Shape::Halo);
        self.sprite(
            [x, y],
            40.0 + 53.0 * phase,
            [t, 0.0, 0.0, 0.54 * (1.0 - phase)],
            Shape::Halo,
        );
        self.sprite([x, y], 32.0, [0.1, 0.82, 1.0, 1.0], Shape::Glow);
        self.sprite([x, y], 18.0, [1.0; 4], Shape::Star);
        for i in 0..350 {
            let seed = i as f32;
            let age = (seed * 0.618034 + t * 0.9).fract();
            let lane = 2.0 * (seed * 0.414214).fract() - 1.0;
            let offset = lane * 14.0 + (seed * 11.0 + age * 8.0).cos() * age * 7.0;
            let along = 5.0 + age * length.clamp(66.0, 108.0);
            let pos = [x + u * along - v * offset, y + v * along + u * offset];
            let hue = lane * 2.5 + 0.7 * (t * 3.0 - age * 5.0).sin();
            let channel = |shift: f32| 0.52 + 0.48 * (hue + shift).cos();
            let color = [channel(0.0), channel(2.1), channel(4.2), 1.0 - age * age];
            if i % 13 == 0 {
                self.sprite(
                    pos,
                    5.5 * (1.0 - age),
                    [1.0, 1.0, 1.0, color[3]],
                    Shape::Star,
                );
            } else {
                self.sprite(pos, 3.3 - 2.1 * age, color, Shape::Dot);
            }
        }
    }

    fn embers(&mut self, [x, y]: [f32; 2], t: f32) {
        for i in 0..92 {
            let seed = i as f32;
            let age = (seed * 0.75488 + t * (0.97 + 0.28 * seed.sin())).fract();
            let spread = 18.0 + 12.0 * age;
            let dx = spread * (seed * 14.1).sin() + 4.0 * (age * 9.0 + seed).cos();
            let dy = age * (45.0 + 18.0 * seed.cos());
            let color = [1.0, 0.39 + 0.61 * age, 0.08, 1.0 - age * age];
            let star = i % 7 == 0;
            self.sprite(
                [x + dx, y - 10.0 - dy],
                (if star { 7.0 } else { 3.6 }) * (1.0 - age * 0.75),
                color,
                if star { Shape::Star } else { Shape::Dot },
            );
        }
    }

    // Draw a tiny row of lights and bodywork along the projected street. Fade
    // at each end so cars appear and disappear gradually at intersections.
    fn traffic(&mut self, start: [f32; 2], end: [f32; 2], t: f32, zoom: f32) {
        let dx = end[0] - start[0];
        let dy = end[1] - start[1];
        let length = dx.hypot(dy).max(1.0);
        let scale = (zoom - 16.0).exp2().min(3.0);
        let (u, v) = (scale * dx / length, scale * dy / length);
        let colors = [[0.98, 0.26, 0.18], [0.03, 0.78, 0.79], [0.99, 0.74, 0.19]];
        for (i, [r, g, b]) in colors.into_iter().enumerate() {
            let progress = (t / 14.0 + i as f32 / 3.0).fract();
            let a = (progress.min(1.0 - progress) * 15.0).min(1.0);
            let x = start[0] + progress * dx;
            let y = start[1] + progress * dy;
            let mut dot = |along: f32, side: f32, radius: f32, color| {
                self.sprite(
                    [x + along * u - side * v, y + along * v + side * u],
                    radius * scale,
                    color,
                    Shape::Dot,
                );
            };
            dot(6.0, 0.0, 5.0, [1.0, 0.97, 0.7, 0.23 * a]);
            dot(-3.0, 0.0, 2.2, [0.98, 0.04, 0.1, a]);
            dot(1.6, 0.0, 3.0, [0.09, 0.1, 0.21, a]);
            dot(-0.8, 0.0, 2.9, [r, g, b, a]);
            for side in [-1.2, 1.2] {
                dot(3.5, side, 1.1, [1.0, 1.0, 0.98, a]);
            }
        }
    }

    fn fireworks(&mut self, [x, y]: [f32; 2], t: f32) {
        self.sprite(
            [x, y],
            65.0,
            [1.0, 0.88, 0.52, (1.0 - 3.0 * t).max(0.0)],
            Shape::Glow,
        );
        // Stagger the sparks along each ray. Drag slows the expansion while
        // gravity curves the trails downward.
        for i in 0..56 {
            let angle = i as f32 * 2.4;
            let speed = 85.0 + 52.0 * (angle * 7.0).sin();
            let (dy, dx) = angle.sin_cos();
            let channel = |shift: f32| 0.62 + 0.38 * (angle + shift).cos();
            for j in 0..8 {
                let age = (t - j as f32 * 0.018).max(0.0);
                let r = speed * (1.0 - (-3.5 * age).exp());
                let point = [x + r * dx, y + r * dy + 68.0 * age * age];
                let alpha = (1.0 - t / 1.5) * (1.0 - j as f32 / 8.0);
                let color = [channel(0.0), channel(2.1), channel(4.2), alpha];
                if j == 0 {
                    self.sprite(point, 14.0, color, Shape::Glow);
                    self.sprite(point, 7.0, [1.0, 1.0, 1.0, alpha], Shape::Star);
                } else {
                    self.sprite(point, 3.6, color, Shape::Dot);
                }
            }
        }
    }

    fn hearts(&mut self, [x, y]: [f32; 2], t: f32) {
        // A flash of light expands ahead of the slower, floating hearts.
        let pulse = (t / 0.64).min(1.0);
        for i in 0..24 {
            let angle = i as f32 * TAU / 24.0;
            let radius =
                25.0 + (100.0 + 17.0 * (angle * 9.0).cos()) * (1.0 - (1.0 - pulse).powi(3));
            self.sprite(
                [
                    x + radius * angle.cos(),
                    y + radius * angle.sin() - 30.0 * pulse,
                ],
                3.0 + 6.0 * (angle * 7.0).cos().abs(),
                [1.0, 0.97, 0.75, 1.0 - pulse],
                Shape::Star,
            );
        }
        for i in 0..18 {
            let age = (t - i as f32 * 0.025).clamp(0.0, 1.0);
            let a = TAU * i as f32 * 0.382;
            let r = 22.0 + 90.0 * (1.0 - (1.0 - age).powi(3));
            let color = [
                1.0,
                0.08 + 0.35 * a.cos().abs(),
                0.46 + 0.3 * a.sin(),
                1.0 - age * age,
            ];
            self.sprite(
                [x + r * a.cos(), y + r * a.sin() - 62.0 * age],
                (11.0 + 5.0 * a.sin()) * (age * 10.0).min(1.0),
                color,
                Shape::Heart,
            );
        }
    }
}
