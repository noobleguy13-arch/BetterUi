# Copyright 2026, BetterUi contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Renders the light of the app flowing into the island, for pour.bin in the app's assets.

    blender -b --factory-startup -P render.py -- OUT_DIR [samples] [gpu|cpu]

The phone puts the live picture of an app on the moving sheet, so what is rendered here is how a
white sheet of liquid takes the light (shade), what it reflects (sheen) and the shadow it throws
on the home screen. No picture of any app is involved.
"""
import os, sys, time
import bpy
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import motion as m

args = sys.argv[sys.argv.index("--") + 1:]
out = args[0]
samples = int(args[1]) if len(args) > 1 else 512
gpu = len(args) < 3 or args[2] == "gpu"
os.makedirs(out, exist_ok=True)
BW, BH = 126, 342    # the baked light, 6 texels per cell of the sheet
SW, SH = 135, 292    # the shadow over the whole screen
K = 0.001


def at(x, y, z):
    return ((x - m.W / 2) * K, (m.H / 2 - y) * K, z * K)


bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene
sc.render.engine = "CYCLES"
sc.cycles.samples = samples
sc.cycles.use_denoising = False
sc.cycles.max_bounces = 8
sc.view_settings.view_transform = "Standard"
used = "CPU"
if gpu:
    prefs = bpy.context.preferences.addons["cycles"].preferences
    for kind in ("OPTIX", "CUDA"):
        try:
            prefs.compute_device_type = kind
        except TypeError:
            continue
        prefs.get_devices()
        cards = [d for d in prefs.devices if d.type == kind]
        if cards:
            for d in prefs.devices:
                d.use = d.type == kind
            sc.cycles.device = "GPU"
            used = kind + ": " + ", ".join(d.name for d in cards)
            break
    else:
        raise SystemExit("No NVIDIA card for Cycles")
print("DEVICE", used, flush=True)

world = bpy.data.worlds.new("w")
sc.world = world
world.use_nodes = True
world.node_tree.nodes["Background"].inputs[0].default_value = (0.8, 0.85, 1.0, 1)
world.node_tree.nodes["Background"].inputs[1].default_value = 0.35


def light(name, pos, size, power, target):
    import mathutils
    d = bpy.data.lights.new(name, "AREA")
    d.shape = "RECTANGLE"
    d.size, d.size_y = size
    d.energy = power
    o = bpy.data.objects.new(name, d)
    o.location = at(*pos)
    o.rotation_euler = (mathutils.Vector(at(*target)) - o.location).to_track_quat("-Z", "Y").to_euler()
    sc.collection.objects.link(o)


light("key", (120, -500, 1700), (1.4, 0.9), 48, (540, 900, 0))
light("strip", (1500, 700, 900), (0.18, 2.2), 16, (540, 700, 0))
light("low", (300, 2700, 900), (1.2, 0.3), 9, (540, 1100, 0))


def material(name, rough, color=(1, 1, 1, 1), coat=0.0):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    p = mat.node_tree.nodes["Principled BSDF"]
    p.inputs["Base Color"].default_value = color
    p.inputs["Roughness"].default_value = rough
    p.inputs["Coat Weight"].default_value = coat
    p.inputs["Coat Roughness"].default_value = 0.06
    return mat


def grid(name, cols, rows, points, uvs=None):
    faces = [(r * cols + c, (r + 1) * cols + c, (r + 1) * cols + c + 1, r * cols + c + 1)
             for r in range(rows - 1) for c in range(cols - 1)]
    me = bpy.data.meshes.new(name)
    me.from_pydata([at(*p) for p in points], [], faces)
    if uvs is not None:
        layer = me.uv_layers.new(name="uv")
        for loop in me.loops:
            layer.data[loop.index].uv = uvs[loop.vertex_index]
    me.polygons.foreach_set("use_smooth", [True] * len(me.polygons))
    me.update()
    o = bpy.data.objects.new(name, me)
    sc.collection.objects.link(o)
    return o


wall = grid("home", 2, 2, [(-2000, -2000, 0), (3000, -2000, 0), (-2000, 4500, 0), (3000, 4500, 0)])
wall.data.materials.append(material("home", 1.0, (0.8, 0.8, 0.8, 1)))
F = m.frames()
uv = [(c / (m.COLS - 1), 1 - r / (m.ROWS - 1)) for r in range(m.ROWS) for c in range(m.COLS)]
skin = grid("app", m.COLS, m.ROWS, F[0].reshape(-1, 3), uv)
liquid = material("liquid", 0.22, coat=1.0)
skin.data.materials.append(liquid)
sub = skin.modifiers.new("round", "SUBSURF")
sub.levels = sub.render_levels = 2
sub.boundary_smooth = "PRESERVE_CORNERS"
bpy.ops.mesh.primitive_uv_sphere_add(segments=48, ring_count=24, location=at(m.PX, m.PY, 40))
pill = bpy.context.object
pill.scale = (0.15, 0.042, 0.03)
pill.data.materials.append(material("pill", 0.5, (0.003, 0.003, 0.003, 1)))

cam = bpy.data.cameras.new("c")
cam.type = "ORTHO"
cam.ortho_scale = m.H * K
co = bpy.data.objects.new("c", cam)
co.location = (0, 0, 5)
sc.collection.objects.link(co)
sc.camera = co
sc.render.bake.view_from = "ACTIVE_CAMERA"

baked = bpy.data.images.new("bake", BW, BH, float_buffer=True, is_data=True)
node = liquid.node_tree.nodes.new("ShaderNodeTexImage")
node.image = baked
liquid.node_tree.nodes.active = node


def bake(kind, **kw):
    bpy.ops.object.select_all(action="DESELECT")
    skin.select_set(True)
    bpy.context.view_layer.objects.active = skin
    bpy.ops.object.bake(type=kind, margin=4, use_clear=True, **kw)
    px = np.empty(BW * BH * 4, np.float32)
    baked.pixels.foreach_get(px)
    return px.reshape(BH, BW, 4)[::-1, :, :3].mean(-1)


def shadow():
    """The home screen without the sheet, seen from the front."""
    sc.render.resolution_x, sc.render.resolution_y, sc.render.resolution_percentage = SW, SH, 100
    s = sc.render.image_settings
    s.file_format, s.color_mode, s.color_depth = "OPEN_EXR", "RGB", "32"
    sc.render.filepath = os.path.join(out, "tmp.exr")
    skin.visible_camera = pill.visible_camera = False
    bpy.ops.render.render(write_still=True)
    skin.visible_camera = pill.visible_camera = True
    im = bpy.data.images.load(sc.render.filepath, check_existing=False)
    px = np.empty(SW * SH * 4, np.float32)
    im.pixels.foreach_get(px)
    bpy.data.images.remove(im)
    return px.reshape(SH, SW, 4)[::-1, :, :3].mean(-1)


skin.hide_render = True
clean = shadow()
skin.hide_render = False
shade, sheen, dark = [], [], []
t0 = time.time()
for i in range(m.FRAMES):
    pts = np.array([at(*p) for p in F[i].reshape(-1, 3)], np.float32)
    skin.data.vertices.foreach_set("co", pts.ravel())
    skin.data.update()
    bpy.context.view_layer.update()
    shade.append(bake("DIFFUSE", pass_filter={"DIRECT", "INDIRECT"}))
    sheen.append(bake("GLOSSY", pass_filter={"DIRECT", "INDIRECT", "COLOR"}))
    dark.append(1 - shadow() / np.maximum(clean, 1e-4))
    print("FRAME %d/%d %.1fs" % (i + 1, m.FRAMES, time.time() - t0), flush=True)
# Points inside the pill have no light. A byte each is plenty: shade in 1/100, the others in 1/255.
small = lambda a, k: np.uint8(np.round(np.clip(np.nan_to_num(np.array(a)) * k, 0, 255)))
np.savez_compressed(os.path.join(out, "light.npz"), shade=small(shade, 100), sheen=small(sheen, 255), dark=small(dark, 255), device=used, samples=samples)
print("DONE", os.path.join(out, "light.npz"), flush=True)
