//! Unrolled 4x16 / 1x16 micro-kernel and vector ops for Y = X W^T + bias on aarch64 NEON.
//!
//! Mirrors `simd.rs` (wasm32+simd128) using baseline ARMv8.0-A NEON intrinsics
//! (`vfmaq_f32`, `vdivq_f32`, `vrndnq_f32`) so it runs on Cortex-A53 and newer.

use core::arch::aarch64::*;

pub(super) const PANEL: usize = 16;

#[inline(always)]
unsafe fn load(row: &[f32; 4]) -> float32x4_t {
    unsafe { vld1q_f32(row.as_ptr()) }
}

#[inline(always)]
unsafe fn store(row: &mut [f32; 4], x: float32x4_t) {
    unsafe { vst1q_f32(row.as_mut_ptr(), x) }
}

#[inline(always)]
unsafe fn silu4(x: float32x4_t) -> float32x4_t {
    unsafe {
        let pos80 = vdupq_n_f32(80.0);
        let neg80 = vdupq_n_f32(-80.0);
        let z = vmaxq_f32(vminq_f32(vnegq_f32(x), pos80), neg80);
        let n = vrndnq_f32(vmulq_f32(z, vdupq_n_f32(std::f32::consts::LOG2_E)));
        let r = vfmaq_f32(z, n, vdupq_n_f32(-0.693_145_75));
        let r = vfmaq_f32(r, n, vdupq_n_f32(-1.428_606_8e-6));
        let mut exp = vdupq_n_f32(1.0 / 720.0);
        for c in [1.0 / 120.0, 1.0 / 24.0, 1.0 / 6.0, 0.5, 1.0, 1.0] {
            exp = vfmaq_f32(vdupq_n_f32(c), exp, r);
        }
        let scale_i = vshlq_n_s32::<23>(vaddq_s32(vcvtq_s32_f32(n), vdupq_n_s32(127)));
        let scale = vreinterpretq_f32_s32(scale_i);
        let denom = vfmaq_f32(vdupq_n_f32(1.0), exp, scale);
        let output = vdivq_f32(x, denom);
        let underflow = vcltq_f32(x, neg80);
        vreinterpretq_f32_u32(vbicq_u32(vreinterpretq_u32_f32(output), underflow))
    }
}

pub(super) fn silu_multiply<'a, 'b>(
    gate: &'a [f32],
    out: &'b mut [f32],
) -> (&'a [f32], &'b mut [f32]) {
    let (gates, gate_tail) = gate.as_chunks::<4>();
    let (rows, out_tail) = out.as_chunks_mut::<4>();
    unsafe {
        for (g, row) in gates.iter().zip(rows) {
            store(row, vmulq_f32(load(row), silu4(load(g))));
        }
    }
    (gate_tail, out_tail)
}

pub(super) fn silu(values: &mut [f32]) -> &mut [f32] {
    let (vectors, tail) = values.as_chunks_mut::<4>();
    unsafe {
        for vector in vectors {
            store(vector, silu4(load(vector)));
        }
    }
    tail
}

#[inline(always)]
pub(super) fn add_slice(dst: &mut [f32], src: &[f32]) {
    let (d, dt) = dst.as_chunks_mut::<4>();
    let (s, st) = src.as_chunks::<4>();
    unsafe {
        for (a, b) in d.iter_mut().zip(s) {
            store(a, vaddq_f32(load(a), load(b)));
        }
    }
    for (a, b) in dt.iter_mut().zip(st) {
        *a += *b;
    }
}

#[inline(always)]
pub(super) fn add_scaled(dst: &mut [f32], src: &[f32], scale: f32) {
    let (d, dt) = dst.as_chunks_mut::<4>();
    let (s, st) = src.as_chunks::<4>();
    unsafe {
        let vscale = vdupq_n_f32(scale);
        for (a, b) in d.iter_mut().zip(s) {
            store(a, vfmaq_f32(load(a), vscale, load(b)));
        }
    }
    for (a, b) in dt.iter_mut().zip(st) {
        *a += scale * *b;
    }
}

#[inline(always)]
pub(super) fn madd_slice(dst: &mut [f32], w: &[f32], v: &[f32]) {
    let (d, dt) = dst.as_chunks_mut::<4>();
    let (wc, wt) = w.as_chunks::<4>();
    let (vc, vt) = v.as_chunks::<4>();
    unsafe {
        for ((a, b), c) in d.iter_mut().zip(wc).zip(vc) {
            store(a, vfmaq_f32(load(a), load(b), load(c)));
        }
    }
    for ((a, b), c) in dt.iter_mut().zip(wt).zip(vt) {
        *a += *b * *c;
    }
}

#[inline(always)]
pub(super) fn dot_f32(a: &[f32], b: &[f32]) -> f32 {
    let (ac, at) = a.as_chunks::<4>();
    let (bc, bt) = b.as_chunks::<4>();
    let mut total = unsafe {
        let mut acc0 = vdupq_n_f32(0.0);
        let mut acc1 = vdupq_n_f32(0.0);
        let mut pairs_a = ac.chunks_exact(2);
        let mut pairs_b = bc.chunks_exact(2);
        for (pa, pb) in pairs_a.by_ref().zip(pairs_b.by_ref()) {
            acc0 = vfmaq_f32(acc0, load(&pa[0]), load(&pb[0]));
            acc1 = vfmaq_f32(acc1, load(&pa[1]), load(&pb[1]));
        }
        for (va, vb) in pairs_a.remainder().iter().zip(pairs_b.remainder()) {
            acc0 = vfmaq_f32(acc0, load(va), load(vb));
        }
        vaddvq_f32(vaddq_f32(acc0, acc1))
    };
    for (x, y) in at.iter().zip(bt) {
        total += x * y;
    }
    total
}

#[inline(always)]
pub(super) fn norm_row(row: &[f32], gain: &[f32], bias: &[f32], out: &mut [f32]) {
    let d = row.len();
    let (rc, rt) = row.as_chunks::<4>();
    unsafe {
        let mut s = vdupq_n_f32(0.0);
        for v in rc {
            s = vaddq_f32(s, load(v));
        }
        let mut sum = vaddvq_f32(s);
        for &x in rt {
            sum += x;
        }
        let mean = sum / d as f32;
        let vmean = vdupq_n_f32(mean);
        let mut vs = vdupq_n_f32(0.0);
        for v in rc {
            let diff = vsubq_f32(load(v), vmean);
            vs = vfmaq_f32(vs, diff, diff);
        }
        let mut var = vaddvq_f32(vs);
        for &x in rt {
            let diff = x - mean;
            var += diff * diff;
        }
        let scale = 1.0 / (var / d as f32 + 1e-5).sqrt();
        let vscale = vdupq_n_f32(scale);
        let (gc, gt) = gain.as_chunks::<4>();
        let (bc, bt) = bias.as_chunks::<4>();
        let (oc, ot) = out.as_chunks_mut::<4>();
        for (((r, g), b), o) in rc.iter().zip(gc).zip(bc).zip(oc) {
            let norm = vmulq_f32(vsubq_f32(load(r), vmean), vscale);
            store(o, vfmaq_f32(load(b), norm, load(g)));
        }
        for (((&r, &g), &b), o) in rt.iter().zip(gt).zip(bt).zip(ot) {
            *o = (r - mean) * scale * g + b;
        }
    }
}

pub(super) fn pack(w: &[f32], k: usize) -> Vec<f32> {
    let mut packed = Vec::with_capacity(w.len());
    for panel in w.chunks_exact(PANEL * k) {
        for offset in 0..k {
            for lane in 0..PANEL {
                packed.push(panel[lane * k + offset]);
            }
        }
    }
    packed
}

#[inline(always)]
unsafe fn store_bias(
    dst: &mut [f32],
    bias: &[f32],
    a0: float32x4_t,
    a1: float32x4_t,
    a2: float32x4_t,
    a3: float32x4_t,
) {
    let bs = bias.as_chunks::<4>().0;
    let chunks = dst.as_chunks_mut::<4>().0;
    unsafe {
        store(&mut chunks[0], vaddq_f32(a0, load(&bs[0])));
        store(&mut chunks[1], vaddq_f32(a1, load(&bs[1])));
        store(&mut chunks[2], vaddq_f32(a2, load(&bs[2])));
        store(&mut chunks[3], vaddq_f32(a3, load(&bs[3])));
    }
}

pub(super) fn panel(x: &[f32], packed: &[f32], bias: &[f32], k: usize, y: &mut [f32]) {
    let n = bias.len();
    unsafe {
        for (block, weights) in packed.chunks_exact(PANEL * k).enumerate() {
            let col = block * PANEL;
            let biases = &bias[col..col + PANEL];
            let wrows = weights.as_chunks::<PANEL>().0;

            let mut quads = x.chunks_exact(4 * k);
            let mut dests = y.chunks_exact_mut(4 * n);
            for (inp, out) in quads.by_ref().zip(dests.by_ref()) {
                let z = vdupq_n_f32(0.0);
                let (mut a0, mut a1, mut a2, mut a3) = (z, z, z, z);
                let (mut b0, mut b1, mut b2, mut b3) = (z, z, z, z);
                let (mut c0, mut c1, mut c2, mut c3) = (z, z, z, z);
                let (mut d0, mut d1, mut d2, mut d3) = (z, z, z, z);
                let x0 = &inp[..k];
                let x1 = &inp[k..2 * k];
                let x2 = &inp[2 * k..3 * k];
                let x3 = &inp[3 * k..4 * k];
                for i in 0..k {
                    let w = wrows.get_unchecked(i).as_chunks::<4>().0;
                    let r0 = vdupq_n_f32(*x0.get_unchecked(i));
                    let r1 = vdupq_n_f32(*x1.get_unchecked(i));
                    let r2 = vdupq_n_f32(*x2.get_unchecked(i));
                    let r3 = vdupq_n_f32(*x3.get_unchecked(i));
                    let wv = load(&w[0]);
                    a0 = vfmaq_f32(a0, r0, wv);
                    b0 = vfmaq_f32(b0, r1, wv);
                    c0 = vfmaq_f32(c0, r2, wv);
                    d0 = vfmaq_f32(d0, r3, wv);
                    let wv = load(&w[1]);
                    a1 = vfmaq_f32(a1, r0, wv);
                    b1 = vfmaq_f32(b1, r1, wv);
                    c1 = vfmaq_f32(c1, r2, wv);
                    d1 = vfmaq_f32(d1, r3, wv);
                    let wv = load(&w[2]);
                    a2 = vfmaq_f32(a2, r0, wv);
                    b2 = vfmaq_f32(b2, r1, wv);
                    c2 = vfmaq_f32(c2, r2, wv);
                    d2 = vfmaq_f32(d2, r3, wv);
                    let wv = load(&w[3]);
                    a3 = vfmaq_f32(a3, r0, wv);
                    b3 = vfmaq_f32(b3, r1, wv);
                    c3 = vfmaq_f32(c3, r2, wv);
                    d3 = vfmaq_f32(d3, r3, wv);
                }
                store_bias(&mut out[col..col + PANEL], biases, a0, a1, a2, a3);
                store_bias(&mut out[n + col..n + col + PANEL], biases, b0, b1, b2, b3);
                store_bias(
                    &mut out[2 * n + col..2 * n + col + PANEL],
                    biases,
                    c0,
                    c1,
                    c2,
                    c3,
                );
                store_bias(
                    &mut out[3 * n + col..3 * n + col + PANEL],
                    biases,
                    d0,
                    d1,
                    d2,
                    d3,
                );
            }
            for (row, out) in quads
                .remainder()
                .chunks_exact(k)
                .zip(dests.into_remainder().chunks_exact_mut(n))
            {
                let z = vdupq_n_f32(0.0);
                let (mut a0, mut a1, mut a2, mut a3) = (z, z, z, z);
                for i in 0..k {
                    let w = wrows.get_unchecked(i).as_chunks::<4>().0;
                    let r0 = vdupq_n_f32(*row.get_unchecked(i));
                    a0 = vfmaq_f32(a0, r0, load(&w[0]));
                    a1 = vfmaq_f32(a1, r0, load(&w[1]));
                    a2 = vfmaq_f32(a2, r0, load(&w[2]));
                    a3 = vfmaq_f32(a3, r0, load(&w[3]));
                }
                store_bias(&mut out[col..col + PANEL], biases, a0, a1, a2, a3);
            }
        }
    }
}
