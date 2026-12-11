#!/usr/bin/env python3
"""Seed an emulator with TidyByte fixture media that the app does NOT own.

Requirements: Python 3, Pillow, ffmpeg, adb (run `source scripts/env.sh` first).

Usage:
    python3 scripts/fixtures/seed.py --serial emulator-5582            # all sets, 4,500 bulk JPEGs
    python3 scripts/fixtures/seed.py --serial emulator-5582 --sets bulk --count 25000
    python3 scripts/fixtures/seed.py --serial emulator-5582 --sets exact,near,distinct
    python3 scripts/fixtures/seed.py --serial emulator-5582 --clean

How it works:
1. Generates the files on the host in a temp folder that mirrors the device paths.
2. Sets each file's mtime to its capture time, then pushes it with `adb push`. adb writes as
   the shell user, so MediaStore records no owner the app could match.
3. Runs a media scan (`content call --method scan_volume`), which re-reads EXIF dates.
4. Marks the favorites set with `content update ... is_favorite`.
5. Prints a table of files pushed and MediaStore rows found per folder.

Sets and device folders (paths are relative to /sdcard):
    exact        Pictures/TBSeed/Duplicates/       5 groups of 2-3 byte-identical copies (dup_<g>_<copy>.jpg)
    near         Pictures/TBSeed/NearDuplicates/   12 bases x (orig, resize, reencode, crop, bright) (near_<b>_<variant>.jpg)
    distinct     Pictures/TBSeed/Distinct/         32 photos: 4 scene kinds x 8 seeds (distinct_<kind>_<seed>.jpg);
                                                   same kind = hard negatives
    bursts       DCIM/TBSeed/BurstsPixel/          PXL_..RAW-0n..jpg series and 0000nIMG_0000n_BURST<ts>[_COVER].jpg series
                 DCIM/TBSeed/BurstsSamsung/        yyyyMMdd_HHmmss_00n.jpg series
                 DCIM/TBSeed/Rapid/                IMG_1001..1004 within 0.8 s (no burst names); IMG_2001..2003 10 s apart (control)
    quality      Pictures/TBSeed/Blurry|Dark|Overexposed/   6 each
    text         Pictures/TBSeed/Text/             paragraphs, receipts, a document
    screenshots  Pictures/Screenshots/ (Pixel PNG), DCIM/Screenshots/ (Samsung JPG)
    recordings   Movies/Screen recordings/ (Pixel), DCIM/Screen recordings/ (Samsung)
    chat         Pictures/WhatsApp/, Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/, Pictures/Telegram/
    favorites    Pictures/TBSeed/Favorites/        5 JPEGs marked IS_FAVORITE=1
    faces        Pictures/TBSeed/Faces/            assets/face_01.jpg, face_02.jpg (AI-generated people, agnes-image-2.5-flash,
                                                   not real persons) for ML Kit face detection
    motion       DCIM/TBSeed/MotionPhotos/         1 Motion Photo 1.0 (JPEG + XMP Container:Directory + appended MP4)
    videos       Movies/TBSeed/Videos/             720p 5 s, 1080p 12 s, 720p 30 s (ffmpeg testsrc2)
    large        Movies/TBSeed/Large/              3 videos over 50 MB
    bulk         Pictures/TBSeed/Bulk/             --count small JPEGs, each with a distinct DateTimeOriginal

Every JPEG has EXIF DateTimeOriginal + OffsetTimeOriginal (+00:00), so DATE_TAKEN is deterministic.

--clean deletes the TBSeed folders and the spike scratch folders (Pictures|DCIM/SpikeAlbum) with rm -rf.
In shared folders (Screenshots, WhatsApp, ...) it deletes only the files listed in the device-side
manifest /data/local/tmp/tbseed/manifest.txt, then removes those folders only if they are empty.
"""
import argparse
import datetime as dt
import io
import os
import random
import shutil
import subprocess
import sys
import tempfile
from collections import Counter, defaultdict

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

OWNED_DIRS = ["Pictures/TBSeed", "DCIM/TBSeed", "Movies/TBSeed", "Pictures/SpikeAlbum", "DCIM/SpikeAlbum"]
MANIFEST = "/data/local/tmp/tbseed/manifest.txt"
KEEP_DIRS = {"Pictures", "DCIM", "Movies", "Download", "Android", "Android/media"}
ALL_SETS = ["exact", "near", "distinct", "bursts", "quality", "text", "screenshots", "recordings",
            "chat", "favorites", "faces", "motion", "videos", "large", "bulk"]
ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "assets")
UTC = dt.timezone.utc


# ---------- helpers ----------

def adb(serial, *args, check=True, capture=True):
    r = subprocess.run(["adb", "-s", serial, *args], capture_output=capture, text=True)
    if check and r.returncode != 0:
        sys.exit(f"adb {' '.join(args)} failed: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout if capture else ""


def shell_quote(s):
    return "'" + s.replace("'", "'\\''") + "'"


def exif_bytes(when, subsec_ms=0):
    exif = Image.Exif()
    stamp = when.strftime("%Y:%m:%d %H:%M:%S")
    exif[0x010F] = "Google"          # Make
    exif[0x0110] = "Pixel 8"         # Model
    exif[0x0132] = stamp             # DateTime
    sub = exif.get_ifd(0x8769)       # Exif IFD
    sub[0x9003] = stamp              # DateTimeOriginal
    sub[0x9004] = stamp              # DateTimeDigitized
    sub[0x9011] = "+00:00"           # OffsetTimeOriginal
    sub[0x9291] = f"{subsec_ms:03d}"  # SubSecTimeOriginal
    return exif.tobytes()


class Out:
    """Collects generated files under a host root that mirrors /sdcard."""

    def __init__(self, root):
        self.root = root
        self.files = []  # (set, relpath, when)

    def path(self, rel):
        p = os.path.join(self.root, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        return p

    def add(self, set_name, rel, when):
        ts = when.timestamp()
        os.utime(os.path.join(self.root, rel), (ts, ts))
        self.files.append((set_name, rel, when))

    def jpeg(self, set_name, rel, img, when, quality=90, subsec_ms=0):
        img.convert("RGB").save(self.path(rel), "JPEG", quality=quality, exif=exif_bytes(when, subsec_ms))
        self.add(set_name, rel, when)

    def raw(self, set_name, rel, data, when):
        with open(self.path(rel), "wb") as f:
            f.write(data)
        self.add(set_name, rel, when)


def ffmpeg(args):
    r = subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *args], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit(f"ffmpeg failed: {r.stderr}")


def video(path, size, seconds, when, extra_filter="", bitrate=None, rate=30):
    src = f"testsrc2=size={size}:rate={rate}" + (f",{extra_filter}" if extra_filter else "")
    enc = ["-b:v", bitrate, "-maxrate", bitrate, "-bufsize", bitrate] if bitrate else ["-crf", "28"]
    ffmpeg(["-f", "lavfi", "-i", src, "-f", "lavfi", "-i", f"sine=frequency=440:duration={seconds}",
            "-t", str(seconds), "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", *enc,
            "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart",
            "-metadata", f"creation_time={when.strftime('%Y-%m-%dT%H:%M:%S.000000Z')}", path])


# ---------- procedural "photos" ----------

def noise_layer(rng, w, h, amount):
    small = Image.effect_noise((max(1, w // 2), max(1, h // 2)), amount).resize((w, h))
    return small.convert("RGB")


def scene(kind, seed, w=1600, h=1200):
    """Photo-like synthetic scene. Same kind + different seed = similar style, different content."""
    rng = random.Random(f"{kind}-{seed}")
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)

    def rc():
        return tuple(rng.randint(0, 255) for _ in range(3))

    if kind == "landscape":
        top, bottom = rc(), rc()
        for y in range(h):
            t = y / h
            d.line([(0, y), (w, y)], fill=tuple(int(top[i] * (1 - t) + bottom[i] * t) for i in range(3)))
        sx, sy, sr = rng.randint(100, w - 100), rng.randint(60, h // 3), rng.randint(40, 120)
        d.ellipse([sx - sr, sy - sr, sx + sr, sy + sr], fill=rc())
        for layer in range(3):
            base = h // 2 + layer * h // 10
            pts = [(0, h)] + [(x, base - rng.randint(0, h // 4)) for x in range(0, w + 160, 160)] + [(w, h)]
            d.polygon(pts, fill=rc())
        for _ in range(rng.randint(6, 18)):
            tx, ty = rng.randint(0, w), rng.randint(int(h * 0.7), h)
            d.polygon([(tx, ty - rng.randint(60, 180)), (tx - 40, ty), (tx + 40, ty)], fill=rc())
    elif kind == "stilllife":
        d.rectangle([0, 0, w, h], fill=rc())
        d.rectangle([0, int(h * rng.uniform(0.55, 0.75)), w, h], fill=rc())
        for _ in range(rng.randint(3, 7)):
            cx, cy, r = rng.randint(150, w - 150), rng.randint(h // 3, h - 150), rng.randint(60, 220)
            col = rc()
            for k in range(r, 0, -6):  # radial shading
                f = 0.5 + 0.5 * k / r
                d.ellipse([cx - k, cy - k, cx + k, cy + k], fill=tuple(int(c * f) for c in col))
    elif kind == "city":
        d.rectangle([0, 0, w, h], fill=rc())
        x = 0
        while x < w:
            bw, bh = rng.randint(80, 240), rng.randint(h // 4, int(h * 0.9))
            col = rc()
            d.rectangle([x, h - bh, x + bw, h], fill=col)
            lit = rc()
            for wy in range(h - bh + 20, h - 20, 40):
                for wx in range(x + 12, x + bw - 20, 30):
                    if rng.random() < 0.6:
                        d.rectangle([wx, wy, wx + 14, wy + 22], fill=lit)
            x += bw + rng.randint(0, 30)
    else:  # texture
        small = Image.effect_noise((w // 40, h // 40), 90).resize((w, h), Image.BICUBIC)
        a, b = rc(), rc()
        img = Image.merge("RGB", [small.point(lambda v, lo=a[i], hi=b[i]: lo + (hi - lo) * v // 255) for i in range(3)])
        d = ImageDraw.Draw(img)
        for _ in range(rng.randint(10, 30)):
            x0, y0 = rng.randint(0, w), rng.randint(0, h)
            d.line([x0, y0, x0 + rng.randint(-400, 400), y0 + rng.randint(-400, 400)], fill=rc(), width=rng.randint(2, 12))
    img = Image.blend(img, noise_layer(rng, w, h, 40), 0.08)  # sensor grain
    return img.filter(ImageFilter.GaussianBlur(0.8))


KINDS = ["landscape", "stilllife", "city", "texture"]


def font(size):
    return ImageFont.load_default(size=size)


LOREM = ("Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut "
         "labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco "
         "laboris nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in reprehenderit in "
         "voluptate velit esse cillum dolore eu fugiat nulla pariatur.").split()


def wrap(words, per_line):
    return [" ".join(words[i:i + per_line]) for i in range(0, len(words), per_line)]


def photographed(img, seed):
    """Make a flat render look like a phone photo of paper: tilt, paper tone, grain."""
    rng = random.Random(seed)
    img = img.rotate(rng.uniform(-3, 3), expand=True, fillcolor=(70, 60, 50))
    img = Image.blend(img, noise_layer(rng, img.width, img.height, 30), 0.06)
    return img.filter(ImageFilter.GaussianBlur(0.6))


def text_page(seed):
    img = Image.new("RGB", (1200, 1600), (245, 242, 232))
    d = ImageDraw.Draw(img)
    rng = random.Random(seed)
    words = LOREM[:]
    rng.shuffle(words)
    y = 80
    for line in wrap(words * 3, 7):
        d.text((80, y), line, fill=(20, 20, 20), font=font(40))
        y += 58
    return photographed(img, seed)


def receipt(seed):
    rng = random.Random(seed)
    img = Image.new("RGB", (700, 1500), (250, 250, 248))
    d = ImageDraw.Draw(img)
    d.text((180, 60), "CORNER MARKET", fill=(0, 0, 0), font=font(48))
    d.text((200, 130), "Receipt #%05d" % rng.randint(1, 99999), fill=(0, 0, 0), font=font(32))
    y, total = 220, 0.0
    for item in ["Milk", "Bread", "Coffee beans", "Apples", "Eggs 12", "Rice 2kg", "Olive oil", "Tea"]:
        price = round(rng.uniform(1, 15), 2)
        total += price
        d.text((60, y), item, fill=(0, 0, 0), font=font(34))
        d.text((520, y), f"{price:6.2f}", fill=(0, 0, 0), font=font(34))
        y += 60
    d.text((60, y + 40), "TOTAL", fill=(0, 0, 0), font=font(40))
    d.text((500, y + 40), f"{total:7.2f}", fill=(0, 0, 0), font=font(40))
    d.text((140, y + 160), "Thank you for shopping", fill=(0, 0, 0), font=font(32))
    return photographed(img, seed)


def document(seed):
    img = Image.new("RGB", (1240, 1754), (255, 255, 255))
    d = ImageDraw.Draw(img)
    d.text((100, 100), "Quarterly Report", fill=(0, 0, 0), font=font(72))
    d.text((100, 200), "Section 1: Summary", fill=(30, 30, 30), font=font(44))
    y = 280
    for line in wrap(LOREM * 2, 8):
        d.text((100, y), line, fill=(30, 30, 30), font=font(34))
        y += 50
    d.text((100, y + 40), "Section 2: Results", fill=(30, 30, 30), font=font(44))
    y += 120
    for line in wrap(LOREM, 8):
        d.text((100, y), line, fill=(30, 30, 30), font=font(34))
        y += 50
    return photographed(img, seed)


def phone_ui(seed, w=1080, h=2400):
    rng = random.Random(seed)
    img = Image.new("RGB", (w, h), (250, 250, 250))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w, 90], fill=(30, 30, 30))
    d.text((40, 20), "10:%02d" % rng.randint(0, 59), fill=(255, 255, 255), font=font(40))
    d.rectangle([0, 90, w, 260], fill=tuple(rng.randint(0, 200) for _ in range(3)))
    d.text((40, 140), rng.choice(["Inbox", "Settings", "Gallery", "Messages"]), fill=(255, 255, 255), font=font(60))
    for i in range(10):
        y = 300 + i * 200
        d.ellipse([40, y, 160, y + 120], fill=tuple(rng.randint(60, 220) for _ in range(3)))
        d.text((200, y + 10), " ".join(rng.sample(LOREM, 3)), fill=(20, 20, 20), font=font(42))
        d.text((200, y + 70), " ".join(rng.sample(LOREM, 5)), fill=(110, 110, 110), font=font(32))
    return img


# ---------- sets ----------

def gen_exact(o, base):
    for g in range(5):
        when = base + dt.timedelta(days=g, hours=9)
        buf = io.BytesIO()
        scene(KINDS[g % 4], 100 + g).save(buf, "JPEG", quality=90, exif=exif_bytes(when))
        for c in "abc"[: 2 + g % 2]:
            o.raw("exact", f"Pictures/TBSeed/Duplicates/dup_{g:02d}_{c}.jpg", buf.getvalue(), when)


def gen_near(o, base):
    for b in range(12):
        src = scene(KINDS[b % 4], 200 + b)
        when = base + dt.timedelta(days=b, hours=10)
        w, h = src.size
        variants = {
            "orig": (src, 92),
            "resize": (src.resize((w // 2, h // 2), Image.LANCZOS), 90),
            "reencode": (src, 35),
            "crop": (src.crop((int(w * .05), int(h * .05), int(w * .95), int(h * .95))), 90),
            "bright": (ImageEnhance.Brightness(src).enhance(1.12), 90),
        }
        for i, (name, (img, q)) in enumerate(variants.items()):
            o.jpeg("near", f"Pictures/TBSeed/NearDuplicates/near_{b:02d}_{name}.jpg", img,
                   when + dt.timedelta(minutes=i), quality=q)


def gen_distinct(o, base):
    for k, kind in enumerate(KINDS):
        for s in range(8):
            o.jpeg("distinct", f"Pictures/TBSeed/Distinct/distinct_{kind}_{s}.jpg", scene(kind, 300 + s),
                   base + dt.timedelta(days=k * 8 + s, hours=11))


def burst_frames(seed, n, w=1600, h=1200):
    src = scene(KINDS[seed % 4], 400 + seed, w + 80, h + 80)
    rng = random.Random(seed)
    for i in range(n):
        dx, dy = rng.randint(0, 4) + i, rng.randint(0, 4)  # hand shake: at most 8 px across 5 frames (dHash bound 10)
        yield src.crop((dx, dy, dx + w, dy + h))


def gen_bursts(o, base):
    t = base.replace(hour=10, minute=15)
    stamp = t.strftime("%Y%m%d_%H%M%S") + "123"
    for i, img in enumerate(burst_frames(1, 5)):
        tag = "MP.COVER" if i == 0 else "ORIGINAL"
        o.jpeg("bursts", f"DCIM/TBSeed/BurstsPixel/PXL_{stamp}.RAW-{i + 1:02d}.{tag}.jpg", img,
               t + dt.timedelta(milliseconds=120 * i), subsec_ms=(123 + 120 * i) % 1000)
    t2 = t + dt.timedelta(minutes=5)
    burst_id = t2.strftime("%Y%m%d%H%M%S") + "456"
    for i, img in enumerate(burst_frames(2, 5)):
        cover = "_COVER" if i == 0 else ""
        o.jpeg("bursts", f"DCIM/TBSeed/BurstsPixel/{i:05d}IMG_{i:05d}_BURST{burst_id}{cover}.jpg", img,
               t2 + dt.timedelta(milliseconds=100 * i), subsec_ms=(456 + 100 * i) % 1000)
    t3 = t + dt.timedelta(hours=2)
    for i, img in enumerate(burst_frames(3, 6)):
        o.jpeg("bursts", f"DCIM/TBSeed/BurstsSamsung/{t3.strftime('%Y%m%d_%H%M%S')}_{i + 1:03d}.jpg", img,
               t3 + dt.timedelta(milliseconds=150 * i), subsec_ms=150 * i)
    t4 = t + dt.timedelta(days=1)
    for i, (img, ms) in enumerate(zip(burst_frames(4, 4), [0, 250, 500, 800])):
        o.jpeg("bursts", f"DCIM/TBSeed/Rapid/IMG_{1001 + i}.jpg", img, t4 + dt.timedelta(milliseconds=ms), subsec_ms=ms)
    for i, img in enumerate(burst_frames(5, 3)):
        o.jpeg("bursts", f"DCIM/TBSeed/Rapid/IMG_{2001 + i}.jpg", img, t4 + dt.timedelta(minutes=10, seconds=10 * i))


def gen_quality(o, base):
    for i in range(6):
        src = scene(KINDS[i % 4], 500 + i)
        o.jpeg("quality", f"Pictures/TBSeed/Blurry/blurry_{i}.jpg", src.filter(ImageFilter.GaussianBlur(8)),
               base + dt.timedelta(days=i, hours=12))
        o.jpeg("quality", f"Pictures/TBSeed/Dark/dark_{i}.jpg", ImageEnhance.Brightness(src).enhance(0.12),
               base + dt.timedelta(days=i, hours=13))
        # 90 % white keeps the mean luma at 0.9 or more for every scene (the 0.88 limit); a brightness gain did not.
        o.jpeg("quality", f"Pictures/TBSeed/Overexposed/overexposed_{i}.jpg",
               Image.blend(src.convert("RGB"), Image.new("RGB", src.size, "white"), 0.9), base + dt.timedelta(days=i, hours=14))


def gen_text(o, base):
    for i in range(3):
        o.jpeg("text", f"Pictures/TBSeed/Text/IMG_text_page_{i}.jpg", text_page(600 + i), base + dt.timedelta(days=i, hours=15))
        o.jpeg("text", f"Pictures/TBSeed/Text/IMG_receipt_{i}.jpg", receipt(610 + i), base + dt.timedelta(days=i, hours=16))
    o.jpeg("text", "Pictures/TBSeed/Text/IMG_document_0.jpg", document(620), base + dt.timedelta(days=4, hours=9))


def gen_screenshots(o, base):
    for i in range(4):
        when = base + dt.timedelta(days=i, hours=17, minutes=i)
        rel = f"Pictures/Screenshots/Screenshot_{when.strftime('%Y%m%d-%H%M%S')}.png"
        phone_ui(700 + i).save(o.path(rel), "PNG")
        o.add("screenshots", rel, when)
        when2 = when + dt.timedelta(hours=1)
        o.jpeg("screenshots", f"DCIM/Screenshots/Screenshot_{when2.strftime('%Y%m%d_%H%M%S')}_Chrome.jpg",
               phone_ui(710 + i), when2)


def gen_recordings(o, base):
    for i in range(2):
        when = base + dt.timedelta(days=i, hours=18)
        rel = f"Movies/Screen recordings/Screen_recording_{when.strftime('%Y%m%d_%H%M%S')}.mp4"
        video(o.path(rel), "720x1600", 5, when)
        o.add("recordings", rel, when)
    when = base + dt.timedelta(days=3, hours=18)
    rel = f"DCIM/Screen recordings/Screen_Recording_{when.strftime('%Y%m%d-%H%M%S')}_Chrome.mp4"
    video(o.path(rel), "720x1600", 5, when)
    o.add("recordings", rel, when)
    # The Pixel recorder on API 36 (Wave 1 QA item 8).
    when = base + dt.timedelta(days=4, hours=18)
    rel = f"Movies/screen-{when.strftime('%Y%m%d-%H%M%S')}.mp4"
    video(o.path(rel), "720x1600", 5, when)
    o.add("recordings", rel, when)


def gen_chat(o, base):
    for i in range(4):
        when = base + dt.timedelta(days=i, hours=19)
        d = when.strftime("%Y%m%d")
        o.jpeg("chat", f"Pictures/WhatsApp/IMG-{d}-WA{i:04d}.jpg", scene(KINDS[i % 4], 800 + i), when, quality=70)
        o.jpeg("chat", f"Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-{d}-WA{10 + i:04d}.jpg",
               scene(KINDS[i % 4], 810 + i), when + dt.timedelta(minutes=5), quality=70)
        o.jpeg("chat", f"Pictures/Telegram/photo_{when.strftime('%Y-%m-%d_%H-%M-%S')}.jpg",
               scene(KINDS[i % 4], 820 + i), when + dt.timedelta(minutes=10), quality=75)


def gen_favorites(o, base):
    for i in range(5):
        o.jpeg("favorites", f"Pictures/TBSeed/Favorites/fav_{i:02d}.jpg", scene(KINDS[i % 4], 900 + i),
               base + dt.timedelta(days=i, hours=8))


def gen_faces(o, base):
    for i, name in enumerate(["face_01.jpg", "face_02.jpg"]):
        o.jpeg("faces", f"Pictures/TBSeed/Faces/{name}", Image.open(os.path.join(ASSETS, name)),
               base + dt.timedelta(days=i, hours=12))


def motion_xmp(video_len):
    return f"""<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="TidyByte seed">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
   GCamera:MotionPhoto="1"
   GCamera:MotionPhotoVersion="1"
   GCamera:MotionPhotoPresentationTimestampUs="0">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="{video_len}" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>""".encode()


def gen_motion(o, base, tmp):
    when = base.replace(hour=10, minute=15)
    clip = os.path.join(tmp, "motion.mp4")
    video(clip, "1280x720", 3, when)
    mp4 = open(clip, "rb").read()
    buf = io.BytesIO()
    burst = next(burst_frames(6, 1))
    burst.save(buf, "JPEG", quality=90, exif=exif_bytes(when))
    jpg = buf.getvalue()
    payload = b"http://ns.adobe.com/xap/1.0/\x00" + motion_xmp(len(mp4))
    app1 = b"\xff\xe1" + (len(payload) + 2).to_bytes(2, "big") + payload
    # Insert the XMP APP1 right after the EXIF APP1 that follows SOI.
    exif_end = 4 + int.from_bytes(jpg[4:6], "big") if jpg[2:4] == b"\xff\xe1" else 2
    data = jpg[:exif_end] + app1 + jpg[exif_end:] + mp4
    o.raw("motion", f"DCIM/TBSeed/MotionPhotos/PXL_{when.strftime('%Y%m%d_%H%M%S')}123.MP.jpg", data, when)


def gen_videos(o, base):
    for i, (size, secs) in enumerate([("1280x720", 5), ("1920x1080", 12), ("1280x720", 30)]):
        when = base + dt.timedelta(days=i, hours=20)
        rel = f"Movies/TBSeed/Videos/clip_{size.split('x')[1]}p_{secs}s.mp4"
        video(o.path(rel), size, secs, when)
        o.add("videos", rel, when)


def gen_large(o, base):
    # Grain defeats compression, so the bitrate sets the size: 24 Mbit/s x seconds / 8.
    for i, secs in enumerate([20, 25, 32]):
        when = base + dt.timedelta(days=i, hours=21)
        rel = f"Movies/TBSeed/Large/large_{i + 1}_{secs}s.mp4"
        video(o.path(rel), "1280x720", secs, when, extra_filter="noise=alls=60:allf=t+u", bitrate="24M")
        o.add("large", rel, when)


def gen_bulk(o, base, count):
    step = max(60, 4 * 365 * 86400 // max(count, 1))
    for i in range(count):
        when = base + dt.timedelta(seconds=i * step)
        rng = random.Random(i)
        img = Image.new("RGB", (320, 240), tuple(rng.randint(0, 255) for _ in range(3)))
        d = ImageDraw.Draw(img)
        d.rectangle([rng.randint(0, 160), rng.randint(0, 120), rng.randint(160, 320), rng.randint(120, 240)],
                    fill=tuple(rng.randint(0, 255) for _ in range(3)))
        d.text((10, 10), f"#{i:05d}", fill=(255, 255, 255), font=font(28))
        o.jpeg("bulk", f"Pictures/TBSeed/Bulk/bulk_{i:05d}.jpg", img, when, quality=80)


# ---------- device steps ----------

def scan(serial):
    out = adb(serial, "shell", "content", "call", "--uri", "content://media", "--method", "scan_volume",
              "--arg", "external_primary", check=False)
    return out.strip()


def media_rows(serial, roots):
    counts = Counter()
    for coll in ("images", "video"):
        where = " OR ".join(f"relative_path LIKE '{r}%'" for r in roots)
        out = adb(serial, "shell", "content", "query", "--uri", f"content://media/external/{coll}/media",
                  "--projection", "relative_path", "--where", shell_quote(where), check=False)
        for line in out.splitlines():
            if "relative_path=" in line:
                counts[line.split("relative_path=", 1)[1].strip()] += 1
    return counts


def mark_favorites(serial):
    out = adb(serial, "shell", "content", "update", "--uri", "content://media/external/images/media",
              "--bind", "is_favorite:i:1", "--where", shell_quote("relative_path='Pictures/TBSeed/Favorites/'"),
              check=False)
    got = adb(serial, "shell", "content", "query", "--uri", "content://media/external/images/media",
              "--projection", "_display_name", "--where", shell_quote("is_favorite=1 AND relative_path='Pictures/TBSeed/Favorites/'"),
              check=False)
    return out.strip(), sum(1 for line in got.splitlines() if line.startswith("Row:"))


def clean(serial):
    adb(serial, "shell", "rm -rf " + " ".join(shell_quote("/sdcard/" + d) for d in OWNED_DIRS))
    listed = adb(serial, "shell", f"cat {MANIFEST} 2>/dev/null", check=False).splitlines()
    for rel in listed:
        adb(serial, "shell", "rm -f " + shell_quote("/sdcard/" + rel), check=False)
    # Remove emptied folders bottom-up, but never a standard top folder such as DCIM or Android/media.
    for d in sorted({os.path.dirname(r) for r in listed}, key=len, reverse=True):
        while d and d not in KEEP_DIRS:
            if adb(serial, "shell", "rmdir " + shell_quote("/sdcard/" + d) + " 2>/dev/null && echo ok", check=False).strip() != "ok":
                break
            d = os.path.dirname(d)
    adb(serial, "shell", f"rm -f {MANIFEST}", check=False)
    print(f"Removed {', '.join(OWNED_DIRS)} and {len(listed)} manifest files.")
    print("Scan:", scan(serial) or "(no output)")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"), required=not os.environ.get("ANDROID_SERIAL"))
    ap.add_argument("--count", type=int, default=4500, help="bulk JPEG count (25000 for the performance library)")
    ap.add_argument("--sets", default=",".join(ALL_SETS), help="comma list of: " + ",".join(ALL_SETS))
    ap.add_argument("--clean", action="store_true", help="remove what seed.py created, then exit")
    ap.add_argument("--keep", help="keep the host files in this folder instead of a temp folder")
    a = ap.parse_args()

    if a.clean:
        clean(a.serial)
        return
    sets = [s.strip() for s in a.sets.split(",") if s.strip()]
    bad = set(sets) - set(ALL_SETS)
    if bad:
        sys.exit(f"unknown sets: {', '.join(sorted(bad))}")

    tmp = tempfile.mkdtemp(prefix="tbseed-")
    root = a.keep or os.path.join(tmp, "sdcard")
    o = Out(root)
    base = dt.datetime(2024, 3, 1, tzinfo=UTC)
    gens = {
        "exact": lambda: gen_exact(o, base),
        "near": lambda: gen_near(o, base + dt.timedelta(days=20)),
        "distinct": lambda: gen_distinct(o, base + dt.timedelta(days=40)),
        "bursts": lambda: gen_bursts(o, base + dt.timedelta(days=80)),
        "quality": lambda: gen_quality(o, base + dt.timedelta(days=90)),
        "text": lambda: gen_text(o, base + dt.timedelta(days=100)),
        "screenshots": lambda: gen_screenshots(o, base + dt.timedelta(days=110)),
        "recordings": lambda: gen_recordings(o, base + dt.timedelta(days=120)),
        "chat": lambda: gen_chat(o, base + dt.timedelta(days=130)),
        "favorites": lambda: gen_favorites(o, base + dt.timedelta(days=140)),
        "faces": lambda: gen_faces(o, base + dt.timedelta(days=145)),
        "motion": lambda: gen_motion(o, base + dt.timedelta(days=150), tmp),
        "videos": lambda: gen_videos(o, base + dt.timedelta(days=160)),
        "large": lambda: gen_large(o, base + dt.timedelta(days=170)),
        "bulk": lambda: gen_bulk(o, dt.datetime(2020, 1, 1, tzinfo=UTC), a.count),
    }
    for s in sets:
        print(f"generating {s} ...", flush=True)
        gens[s]()

    for top in sorted(os.listdir(root)):
        print(f"pushing {top}/ ...", flush=True)
        adb(a.serial, "push", os.path.join(root, top), "/sdcard/")

    shared = [rel for _, rel, _ in o.files if not any(rel.startswith(d + "/") for d in OWNED_DIRS)]
    if shared:
        adb(a.serial, "shell", f"mkdir -p {os.path.dirname(MANIFEST)}")
        listing = "\n".join(shared).replace("'", "'\\''")
        adb(a.serial, "shell", f"printf '%s\\n' '{listing}' >> {MANIFEST}")

    print("Scan:", scan(a.serial) or "(no output)")
    adb(a.serial, "shell", "sync")  # `emu kill` right after a seed otherwise leaves 0-byte files on the next boot
    fav = mark_favorites(a.serial) if "favorites" in sets else None

    pushed = defaultdict(lambda: [0, 0])
    for s, rel, _ in o.files:
        key = (s, os.path.dirname(rel) + "/")
        pushed[key][0] += 1
        pushed[key][1] += os.path.getsize(os.path.join(root, rel))
    rows = media_rows(a.serial, sorted({k[1] for k in pushed}))
    print(f"\n{'set':<12} {'device folder':<62} {'files':>6} {'MB':>8} {'rows':>6}")
    for (s, folder), (n, size) in sorted(pushed.items()):
        print(f"{s:<12} {folder:<62} {n:>6} {size / 1e6:>8.1f} {rows.get(folder, 0):>6}")
    print(f"{'total':<12} {'':<62} {sum(v[0] for v in pushed.values()):>6} "
          f"{sum(v[1] for v in pushed.values()) / 1e6:>8.1f} {sum(rows.get(k[1], 0) for k in pushed):>6}")
    if fav:
        print(f"favorites: update -> {fav[0] or '(no output)'}; rows with is_favorite=1: {fav[1]}")
    if not a.keep:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
