#!/usr/bin/env python3
"""Generate procedural glTF 2.0 binary (.glb) assets for Aura XR Launcher 360 VR."""

import json
import math
import os
import random
import struct


def _normalize(v):
    length = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    if length < 1e-12:
        return (0.0, 1.0, 0.0)
    return (v[0] / length, v[1] / length, v[2] / length)


def _rot_x(p, rad):
    c, s = math.cos(rad), math.sin(rad)
    return (p[0], p[1] * c - p[2] * s, p[1] * s + p[2] * c)


def _rot_y(p, rad):
    c, s = math.cos(rad), math.sin(rad)
    return (p[0] * c + p[2] * s, p[1], -p[0] * s + p[2] * c)


def _rot_z(p, rad):
    c, s = math.cos(rad), math.sin(rad)
    return (p[0] * c - p[1] * s, p[0] * s + p[1] * c, p[2])


def _xform(p, rx=0.0, ry=0.0, rz=0.0, offset=(0.0, 0.0, 0.0)):
    q = _rot_x(p, rx)
    q = _rot_y(q, ry)
    q = _rot_z(q, rz)
    return (q[0] + offset[0], q[1] + offset[1], q[2] + offset[2])


def _xform_normal(n, rx=0.0, ry=0.0, rz=0.0):
    q = _rot_x(n, rx)
    q = _rot_y(q, ry)
    q = _rot_z(q, rz)
    return _normalize(q)


def make_sphere(radius, segs=24, rings=16, inverted=False):
    positions = []
    normals = []
    indices = []
    for r in range(rings + 1):
        phi = math.pi * r / rings
        sp, cp = math.sin(phi), math.cos(phi)
        for s in range(segs + 1):
            theta = 2.0 * math.pi * s / segs
            nx = sp * math.sin(theta)
            ny = cp
            nz = sp * math.cos(theta)
            positions.append((radius * nx, radius * ny, radius * nz))
            normals.append((-nx, -ny, -nz) if inverted else (nx, ny, nz))
    stride = segs + 1
    for r in range(rings):
        for s in range(segs):
            a = r * stride + s
            b = a + 1
            c = a + stride
            d = c + 1
            if inverted:
                indices.extend([a, b, c, b, d, c])
            else:
                indices.extend([a, c, b, b, c, d])
    return positions, normals, indices


def make_torus(major_r, minor_r, major_segs=48, minor_segs=10, rx=0.0, ry=0.0, rz=0.0, offset=(0.0, 0.0, 0.0)):
    positions = []
    normals = []
    indices = []
    for i in range(major_segs + 1):
        u = 2.0 * math.pi * i / major_segs
        cu, su = math.cos(u), math.sin(u)
        for j in range(minor_segs + 1):
            v = 2.0 * math.pi * j / minor_segs
            cv, sv = math.cos(v), math.sin(v)
            px = (major_r + minor_r * cv) * cu
            py = minor_r * sv
            pz = (major_r + minor_r * cv) * su
            nx = cv * cu
            ny = sv
            nz = cv * su
            positions.append(_xform((px, py, pz), rx, ry, rz, offset))
            normals.append(_xform_normal((nx, ny, nz), rx, ry, rz))
    stride = minor_segs + 1
    for i in range(major_segs):
        for j in range(minor_segs):
            a = i * stride + j
            b = a + 1
            c = a + stride
            d = c + 1
            indices.extend([a, c, b, b, c, d])
    return positions, normals, indices


def make_tube_segment(p0, p1, radius, sides=6):
    dx = p1[0] - p0[0]
    dy = p1[1] - p0[1]
    dz = p1[2] - p0[2]
    axis = _normalize((dx, dy, dz))
    up = (0.0, 1.0, 0.0) if abs(axis[1]) < 0.9 else (1.0, 0.0, 0.0)
    # t1 = normalize(up x axis)
    t1 = _normalize((
        up[1] * axis[2] - up[2] * axis[1],
        up[2] * axis[0] - up[0] * axis[2],
        up[0] * axis[1] - up[1] * axis[0],
    ))
    t2 = _normalize((
        axis[1] * t1[2] - axis[2] * t1[1],
        axis[2] * t1[0] - axis[0] * t1[2],
        axis[0] * t1[1] - axis[1] * t1[0],
    ))
    positions = []
    normals = []
    indices = []
    for end_pt in (p0, p1):
        for s in range(sides):
            ang = 2.0 * math.pi * s / sides
            ca, sa = math.cos(ang), math.sin(ang)
            n = _normalize((t1[0] * ca + t2[0] * sa, t1[1] * ca + t2[1] * sa, t1[2] * ca + t2[2] * sa))
            positions.append((end_pt[0] + n[0] * radius, end_pt[1] + n[1] * radius, end_pt[2] + n[2] * radius))
            normals.append(n)
    for s in range(sides):
        ns = (s + 1) % sides
        a, b, c, d = s, ns, sides + s, sides + ns
        indices.extend([a, b, c, b, d, c])
    return positions, normals, indices


def make_octahedron(center, size):
    cx, cy, cz = center
    verts = [
        (cx, cy + size, cz),
        (cx + size, cy, cz),
        (cx, cy, cz + size),
        (cx - size, cy, cz),
        (cx, cy, cz - size),
        (cx, cy - size, cz),
    ]
    tris = [
        (0, 2, 1), (0, 3, 2), (0, 4, 3), (0, 1, 4),
        (5, 1, 2), (5, 2, 3), (5, 3, 4), (5, 4, 1),
    ]
    positions = []
    normals = []
    indices = []
    for i0, i1, i2 in tris:
        p0, p1, p2 = verts[i0], verts[i1], verts[i2]
        e1 = (p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2])
        e2 = (p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2])
        n = _normalize((
            e1[1] * e2[2] - e1[2] * e2[1],
            e1[2] * e2[0] - e1[0] * e2[2],
            e1[0] * e2[1] - e1[1] * e2[0],
        ))
        base = len(positions)
        positions.extend([p0, p1, p2])
        normals.extend([n, n, n])
        indices.extend([base, base + 1, base + 2])
    return positions, normals, indices


def merge_meshes(meshes):
    positions = []
    normals = []
    indices = []
    for p, n, idx in meshes:
        base = len(positions)
        positions.extend(p)
        normals.extend(n)
        indices.extend([i + base for i in idx])
    return positions, normals, indices


class GlbBuilder:
    def __init__(self, name="Scene"):
        self.name = name
        self.bin_data = bytearray()
        self.buffer_views = []
        self.accessors = []
        self.materials = []
        self.primitives = []

    def _pad4(self):
        rem = len(self.bin_data) % 4
        if rem:
            self.bin_data.extend(b"\x00" * (4 - rem))

    def add_material(self, name, base_color, metallic=0.1, roughness=0.12, emissive=(0.0, 0.0, 0.0), alpha_mode="BLEND", double_sided=False):
        mat = {
            "name": name,
            "alphaMode": alpha_mode,
            "doubleSided": double_sided,
            "pbrMetallicRoughness": {
                "baseColorFactor": [float(c) for c in base_color],
                "metallicFactor": float(metallic),
                "roughnessFactor": float(roughness),
            },
            "emissiveFactor": [float(c) for c in emissive],
        }
        idx = len(self.materials)
        self.materials.append(mat)
        return idx

    def _add_vec3_accessor(self, items):
        self._pad4()
        offset = len(self.bin_data)
        xs = [p[0] for p in items]
        ys = [p[1] for p in items]
        zs = [p[2] for p in items]
        for x, y, z in items:
            self.bin_data.extend(struct.pack("<3f", x, y, z))
        byte_len = len(self.bin_data) - offset
        bv_idx = len(self.buffer_views)
        self.buffer_views.append({
            "buffer": 0,
            "byteOffset": offset,
            "byteLength": byte_len,
            "target": 34962,  # ARRAY_BUFFER
        })
        acc_idx = len(self.accessors)
        self.accessors.append({
            "bufferView": bv_idx,
            "componentType": 5126,  # FLOAT
            "count": len(items),
            "type": "VEC3",
            "min": [min(xs), min(ys), min(zs)],
            "max": [max(xs), max(ys), max(zs)],
        })
        return acc_idx

    def _add_index_accessor(self, indices):
        self._pad4()
        offset = len(self.bin_data)
        use_u32 = max(indices) > 65535
        fmt = "<I" if use_u32 else "<H"
        comp_type = 5125 if use_u32 else 5123
        for i in indices:
            self.bin_data.extend(struct.pack(fmt, i))
        byte_len = len(self.bin_data) - offset
        bv_idx = len(self.buffer_views)
        self.buffer_views.append({
            "buffer": 0,
            "byteOffset": offset,
            "byteLength": byte_len,
            "target": 34963,  # ELEMENT_ARRAY_BUFFER
        })
        acc_idx = len(self.accessors)
        self.accessors.append({
            "bufferView": bv_idx,
            "componentType": comp_type,
            "count": len(indices),
            "type": "SCALAR",
            "min": [int(min(indices))],
            "max": [int(max(indices))],
        })
        return acc_idx

    def add_primitive(self, positions, normals, indices, material_idx):
        pos_acc = self._add_vec3_accessor(positions)
        norm_acc = self._add_vec3_accessor(normals)
        idx_acc = self._add_index_accessor(indices)
        self.primitives.append({
            "attributes": {"POSITION": pos_acc, "NORMAL": norm_acc},
            "indices": idx_acc,
            "material": material_idx,
        })

    def write(self, path):
        self._pad4()
        gltf = {
            "asset": {"version": "2.0", "generator": "AuraXRLauncher-generate_holo_assets"},
            "scene": 0,
            "scenes": [{"name": self.name, "nodes": [0]}],
            "nodes": [{"name": self.name, "mesh": 0}],
            "meshes": [{"name": self.name, "primitives": self.primitives}],
            "materials": self.materials,
            "accessors": self.accessors,
            "bufferViews": self.buffer_views,
            "buffers": [{"byteLength": len(self.bin_data)}],
        }
        json_bytes = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
        pad = (4 - (len(json_bytes) % 4)) % 4
        json_bytes += b" " * pad

        total_len = 12 + 8 + len(json_bytes) + 8 + len(self.bin_data)
        out = bytearray()
        out.extend(struct.pack("<III", 0x46546C67, 2, total_len))
        out.extend(struct.pack("<II", len(json_bytes), 0x4E4F534A))
        out.extend(json_bytes)
        out.extend(struct.pack("<II", len(self.bin_data), 0x004E4942))
        out.extend(self.bin_data)

        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(out)
        print(f"WROTE {path} ({len(out)} bytes, {len(self.primitives)} prims)")


def build_app_orb(path, name, glass_rgb, glass_emissive, ring_rgb, ring_emissive, double_halo=False):
    gb = GlbBuilder(name)
    glass_mat = gb.add_material(
        f"{name}_Glass",
        base_color=(glass_rgb[0], glass_rgb[1], glass_rgb[2], 0.20),
        metallic=0.12,
        roughness=0.08,
        emissive=glass_emissive,
        alpha_mode="BLEND",
        double_sided=False,
    )
    ring_mat = gb.add_material(
        f"{name}_Ring",
        base_color=(ring_rgb[0], ring_rgb[1], ring_rgb[2], 0.80),
        metallic=0.25,
        roughness=0.06,
        emissive=ring_emissive,
        alpha_mode="BLEND",
        double_sided=True,
    )
    sp, sn, si = make_sphere(0.064, segs=24, rings=16, inverted=False)
    gb.add_primitive(sp, sn, si, glass_mat)

    r1 = make_torus(0.074, 0.0028, major_segs=48, minor_segs=10, rx=math.radians(14), rz=math.radians(-10))
    if double_halo:
        r2 = make_torus(0.079, 0.0022, major_segs=48, minor_segs=8, rx=math.radians(-28), rz=math.radians(25))
        rp, rn, ri = merge_meshes([r1, r2])
    else:
        rp, rn, ri = r1
    gb.add_primitive(rp, rn, ri, ring_mat)
    gb.write(path)


def build_finger_cursor(path):
    gb = GlbBuilder("FingerCursor")
    core_mat = gb.add_material(
        "CursorCore",
        base_color=(0.75, 0.97, 1.0, 0.92),
        metallic=0.1,
        roughness=0.05,
        emissive=(0.55, 0.95, 1.0),
        alpha_mode="BLEND",
        double_sided=False,
    )
    ring_mat = gb.add_material(
        "CursorRing",
        base_color=(0.35, 0.92, 1.0, 0.78),
        metallic=0.2,
        roughness=0.08,
        emissive=(0.25, 0.88, 1.0),
        alpha_mode="BLEND",
        double_sided=True,
    )
    sp, sn, si = make_sphere(0.013, segs=16, rings=12, inverted=False)
    gb.add_primitive(sp, sn, si, core_mat)
    rp, rn, ri = make_torus(0.020, 0.0018, major_segs=28, minor_segs=8, rx=math.radians(25))
    gb.add_primitive(rp, rn, ri, ring_mat)
    gb.write(path)


def build_vr_dome_env(path):
    gb = GlbBuilder("VrCosmicDome")
    dome_mat = gb.add_material(
        "DeepSpaceShell",
        base_color=(0.020, 0.035, 0.095, 1.0),
        metallic=0.0,
        roughness=1.0,
        emissive=(0.016, 0.028, 0.082),
        alpha_mode="OPAQUE",
        double_sided=True,
    )
    star_mat_a = gb.add_material(
        "StarsCyan",
        base_color=(0.78, 0.94, 1.0, 1.0),
        metallic=0.0,
        roughness=0.2,
        emissive=(0.72, 0.90, 1.0),
        alpha_mode="OPAQUE",
        double_sided=False,
    )
    star_mat_b = gb.add_material(
        "StarsVioletGold",
        base_color=(0.95, 0.84, 1.0, 1.0),
        metallic=0.0,
        roughness=0.2,
        emissive=(0.82, 0.66, 1.0),
        alpha_mode="OPAQUE",
        double_sided=False,
    )
    horizon_mat = gb.add_material(
        "HorizonRings",
        base_color=(0.24, 0.55, 1.0, 0.45),
        metallic=0.2,
        roughness=0.1,
        emissive=(0.18, 0.48, 0.96),
        alpha_mode="BLEND",
        double_sided=True,
    )
    floor_mat = gb.add_material(
        "HoloFloor",
        base_color=(0.20, 0.82, 1.0, 0.55),
        metallic=0.3,
        roughness=0.1,
        emissive=(0.16, 0.72, 0.95),
        alpha_mode="BLEND",
        double_sided=True,
    )

    # Inverted cosmic sphere shell (r=12m)
    dp, dn, di = make_sphere(12.0, segs=32, rings=20, inverted=True)
    gb.add_primitive(dp, dn, di, dome_mat)

    # 220 glowing 3D star diamonds
    rng = random.Random(42)
    stars_a = []
    stars_b = []
    for idx in range(220):
        r = rng.uniform(9.0, 11.2)
        theta = rng.uniform(0.0, 2.0 * math.pi)
        u = rng.uniform(-0.82, 0.98)
        phi = math.acos(u)
        pos = (
            r * math.sin(phi) * math.cos(theta),
            r * math.cos(phi),
            r * math.sin(phi) * math.sin(theta),
        )
        size = rng.uniform(0.032, 0.085)
        mesh = make_octahedron(pos, size)
        if idx % 3 == 0:
            stars_b.append(mesh)
        else:
            stars_a.append(mesh)
    gb.add_primitive(*merge_meshes(stars_a), star_mat_a)
    gb.add_primitive(*merge_meshes(stars_b), star_mat_b)

    # Subtle cosmic horizon rings
    horizon_meshes = [
        make_torus(10.5, 0.028, major_segs=64, minor_segs=6, offset=(0.0, 0.0, 0.0)),
        make_torus(10.0, 0.018, major_segs=64, minor_segs=6, offset=(0.0, 3.2, 0.0)),
        make_torus(10.1, 0.018, major_segs=64, minor_segs=6, offset=(0.0, -2.8, 0.0)),
    ]
    gb.add_primitive(*merge_meshes(horizon_meshes), horizon_mat)

    # Holographic floor grid ring at y=-1.35m for 6DoF grounding
    floor_meshes = [
        make_torus(2.6, 0.018, major_segs=64, minor_segs=6, offset=(0.0, -1.35, 0.0)),
        make_torus(1.4, 0.014, major_segs=48, minor_segs=6, offset=(0.0, -1.35, 0.0)),
    ]
    for s in range(12):
        ang = 2.0 * math.pi * s / 12.0
        p0 = (0.55 * math.cos(ang), -1.35, 0.55 * math.sin(ang))
        p1 = (2.60 * math.cos(ang), -1.35, 2.60 * math.sin(ang))
        floor_meshes.append(make_tube_segment(p0, p1, 0.008, sides=5))
    gb.add_primitive(*merge_meshes(floor_meshes), floor_mat)

    gb.write(path)


def build_constellation_cage(path):
    gb = GlbBuilder("ConstellationCage")
    cage_mat = gb.add_material(
        "GeodesicGlow",
        base_color=(0.30, 0.62, 1.0, 0.28),
        metallic=0.2,
        roughness=0.1,
        emissive=(0.18, 0.42, 0.85),
        alpha_mode="BLEND",
        double_sided=True,
    )
    radius = 0.88
    meshes = []
    # 6 meridian rings
    for i in range(6):
        yaw = math.radians(i * 30.0)
        meshes.append(make_torus(radius, 0.0022, major_segs=56, minor_segs=5, rx=math.radians(90.0), ry=yaw))
    # 5 latitude rings
    for lat_deg in (-44.0, -22.0, 0.0, 24.0, 46.0):
        lat = math.radians(lat_deg)
        ring_r = radius * math.cos(lat)
        ring_y = radius * math.sin(lat)
        meshes.append(make_torus(ring_r, 0.0022, major_segs=56, minor_segs=5, offset=(0.0, ring_y, 0.0)))
    gb.add_primitive(*merge_meshes(meshes), cage_mat)
    gb.write(path)


def make_tapered_cylinder_z(length, r_start, r_end, sides=10):
    """Tapered cylinder extending along -Z from z=0.0 to z=-length."""
    positions = []
    normals = []
    indices = []
    for z, rad in ((0.0, r_start), (-length, r_end)):
        for s in range(sides):
            ang = 2.0 * math.pi * s / sides
            ca, sa = math.cos(ang), math.sin(ang)
            positions.append((rad * ca, rad * sa, z))
            normals.append(_normalize((ca, sa, 0.0)))
    for s in range(sides):
        ns = (s + 1) % sides
        a, b, c, d = s, ns, sides + s, sides + ns
        indices.extend([a, c, b, b, c, d])
    return positions, normals, indices


def build_laser_beam(path):
    gb = GlbBuilder("LaserBeam")
    outer_mat = gb.add_material(
        "LaserGlowOuter",
        base_color=(0.36, 0.88, 1.0, 0.55),
        metallic=0.0,
        roughness=0.1,
        emissive=(0.36, 0.88, 1.0),
        alpha_mode="BLEND",
        double_sided=True,
    )
    core_mat = gb.add_material(
        "LaserCoreInner",
        base_color=(0.88, 0.99, 1.0, 0.95),
        metallic=0.0,
        roughness=0.05,
        emissive=(0.85, 0.98, 1.0),
        alpha_mode="BLEND",
        double_sided=True,
    )
    gb.add_primitive(*make_tapered_cylinder_z(1.0, 0.0028, 0.0016, sides=10), outer_mat)
    gb.add_primitive(*make_tapered_cylinder_z(1.0, 0.0011, 0.0007, sides=8), core_mat)
    gb.write(path)


def build_laser_reticle(path):
    gb = GlbBuilder("LaserReticle")
    ring_mat = gb.add_material(
        "ReticleRing",
        base_color=(0.55, 1.0, 0.94, 0.92),
        metallic=0.0,
        roughness=0.08,
        emissive=(0.55, 1.0, 0.94),
        alpha_mode="BLEND",
        double_sided=True,
    )
    dot_mat = gb.add_material(
        "ReticleCore",
        base_color=(1.0, 1.0, 1.0, 0.98),
        metallic=0.0,
        roughness=0.05,
        emissive=(0.95, 1.0, 1.0),
        alpha_mode="BLEND",
        double_sided=True,
    )
    # Ring oriented in XY plane (facing along Z toward user when rotated to ray normal)
    ring_mesh = make_torus(0.015, 0.0026, major_segs=32, minor_segs=8, rx=math.radians(90.0))
    dot_mesh = make_sphere(0.0052, segs=14, rings=10)
    gb.add_primitive(*ring_mesh, ring_mat)
    gb.add_primitive(*dot_mesh, dot_mat)
    gb.write(path)


def main():
    out_dir = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "models"))
    os.makedirs(out_dir, exist_ok=True)

    # Remove old unused v1 orbs so APK stays lean
    for stale in ("app_bubble_orb.glb", "app_bubble_orb_active.glb"):
        stale_path = os.path.join(out_dir, stale)
        if os.path.exists(stale_path):
            os.remove(stale_path)
            print(f"REMOVED {stale_path}")

    build_app_orb(
        os.path.join(out_dir, "app_orb_cyan.glb"),
        "AppOrbCyan",
        glass_rgb=(0.18, 0.68, 1.0),
        glass_emissive=(0.09, 0.34, 0.62),
        ring_rgb=(0.45, 0.90, 1.0),
        ring_emissive=(0.30, 0.78, 1.0),
        double_halo=False,
    )
    build_app_orb(
        os.path.join(out_dir, "app_orb_emerald.glb"),
        "AppOrbEmerald",
        glass_rgb=(0.15, 0.92, 0.68),
        glass_emissive=(0.08, 0.52, 0.38),
        ring_rgb=(0.35, 1.0, 0.80),
        ring_emissive=(0.24, 0.95, 0.72),
        double_halo=True,
    )
    build_app_orb(
        os.path.join(out_dir, "app_orb_violet.glb"),
        "AppOrbViolet",
        glass_rgb=(0.66, 0.38, 1.0),
        glass_emissive=(0.32, 0.16, 0.58),
        ring_rgb=(0.82, 0.62, 1.0),
        ring_emissive=(0.62, 0.38, 1.0),
        double_halo=False,
    )
    build_app_orb(
        os.path.join(out_dir, "app_orb_amber.glb"),
        "AppOrbAmber",
        glass_rgb=(1.0, 0.68, 0.22),
        glass_emissive=(0.48, 0.30, 0.08),
        ring_rgb=(1.0, 0.82, 0.42),
        ring_emissive=(0.85, 0.58, 0.16),
        double_halo=False,
    )
    build_finger_cursor(os.path.join(out_dir, "finger_cursor.glb"))
    build_vr_dome_env(os.path.join(out_dir, "vr_dome_env.glb"))
    build_constellation_cage(os.path.join(out_dir, "constellation_cage.glb"))
    build_laser_beam(os.path.join(out_dir, "laser_beam.glb"))
    build_laser_reticle(os.path.join(out_dir, "laser_reticle.glb"))


if __name__ == "__main__":
    main()
