#!/usr/bin/env python3
"""Dex type-reference extraction + APK static summary for the ZC Droid
benchmark matrix. Usage:
  dex_types.py types <dex...>            -> sorted type descriptors
  dex_types.py apk <apk|xapk>            -> JSON summary (manifest, libs, types)
  dex_types.py diff <apk> <core-dex...>  -> android/* types missing from core
"""
import sys, os, json, struct, zipfile, io

def dex_types(data: bytes):
    if data[:4] != b"dex\n":
        return set()
    def u32(off): return struct.unpack_from("<I", data, off)[0]
    def u16(off): return struct.unpack_from("<H", data, off)[0]
    string_ids_size, string_ids_off = u32(0x38), u32(0x3C)
    type_ids_size, type_ids_off = u32(0x40), u32(0x44)
    def read_uleb(off):
        r = s = 0
        while True:
            b = data[off]; off += 1
            r |= (b & 0x7F) << s
            if not (b & 0x80): return r, off
            s += 7
    def string_at(idx):
        off = u32(string_ids_off + idx * 4)
        _, off = read_uleb(off)
        end = data.index(b"\x00", off)
        return data[off:end].decode("utf-8", "replace")
    types = set()
    for i in range(type_ids_size):
        desc_idx = u32(type_ids_off + i * 4)
        types.add(string_at(desc_idx))
    return types

def dex_defined(data: bytes):
    """Class descriptors defined by this dex (class_defs)."""
    if data[:4] != b"dex\n":
        return set()
    def u32(off): return struct.unpack_from("<I", data, off)[0]
    string_ids_off = u32(0x3C)
    type_ids_off = u32(0x44)
    class_defs_size, class_defs_off = u32(0x60), u32(0x64)
    def read_uleb(off):
        r = s = 0
        while True:
            b = data[off]; off += 1
            r |= (b & 0x7F) << s
            if not (b & 0x80): return r, off
            s += 7
    def string_at(idx):
        off = u32(string_ids_off + idx * 4)
        _, off = read_uleb(off)
        end = data.index(b"\x00", off)
        return data[off:end].decode("utf-8", "replace")
    out = set()
    for i in range(class_defs_size):
        class_idx = u32(class_defs_off + i * 32)
        desc_idx = u32(type_ids_off + class_idx * 4)
        out.add(string_at(desc_idx))
    return out

def apk_entries(path):
    """Yield (name, bytes) for APK or XAPK/APKS (nested apks flattened)."""
    z = zipfile.ZipFile(path)
    for name in z.namelist():
        if name.endswith(".apk") and "/" not in name.strip("/"):
            inner = zipfile.ZipFile(io.BytesIO(z.read(name)))
            for n2 in inner.namelist():
                yield f"{name}!{n2}", inner.read(n2)
        else:
            yield name, z.read(name)

def axml_strings(data: bytes):
    """Crude AXML string-pool extraction: all printable strings."""
    out = []
    if len(data) < 8: return out
    # string pool chunk: type 0x0001
    off = 8
    while off + 8 <= len(data):
        ctype, hsize, csize = struct.unpack_from("<HHI", data, off)
        if csize < 8: break
        if ctype == 0x0001:
            count, styles, flags, soff, _ = struct.unpack_from("<IIIII", data, off + 8)
            utf8 = bool(flags & 0x100)
            for i in range(count):
                o = off + soff + struct.unpack_from("<I", data, off + hsize + i * 4)[0]
                try:
                    if utf8:
                        def uleb(p):
                            b = data[p]
                            return (b, p + 1) if b < 0x80 else (((b & 0x7F) << 8) | data[p + 1], p + 2)
                        _, p = uleb(o); ln, p = uleb(p)
                        out.append(data[p:p + ln].decode("utf-8", "replace"))
                    else:
                        ln = struct.unpack_from("<H", data, o)[0]
                        if ln & 0x8000:
                            ln = ((ln & 0x7FFF) << 16) | struct.unpack_from("<H", data, o + 2)[0]
                            o += 2
                        out.append(data[o + 2:o + 2 + ln * 2].decode("utf-16-le", "replace"))
                except Exception:
                    pass
            break
        off += csize
    return out

def elf_info(data: bytes):
    """(machine, max LOAD p_align, needed libs) for an ELF."""
    if data[:4] != b"\x7fELF": return None
    is64 = data[4] == 2
    machine = struct.unpack_from("<H", data, 18)[0]
    align, needed = 0, []
    try:
        if is64:
            phoff = struct.unpack_from("<Q", data, 32)[0]
            phentsize, phnum = struct.unpack_from("<HH", data, 54)
            dyn = None
            for i in range(phnum):
                p = phoff + i * phentsize
                ptype = struct.unpack_from("<I", data, p)[0]
                if ptype == 1:
                    align = max(align, struct.unpack_from("<Q", data, p + 48)[0])
                elif ptype == 2:
                    dyn = (struct.unpack_from("<Q", data, p + 8)[0], struct.unpack_from("<Q", data, p + 32)[0])
            if dyn:
                # find DT_STRTAB vaddr->offset via LOAD segments (approx: use vaddr==offset for first LOAD)
                strtab = None; need_offs = []
                for j in range(dyn[1] // 16):
                    tag, val = struct.unpack_from("<qQ", data, dyn[0] + j * 16)
                    if tag == 5: strtab = val
                    elif tag == 1: need_offs.append(val)
                    elif tag == 0: break
                if strtab is not None:
                    for o in need_offs:
                        end = data.index(b"\x00", strtab + o)
                        needed.append(data[strtab + o:end].decode("utf-8", "replace"))
    except Exception:
        pass
    return machine, align, needed

def summarize(path):
    info = {"file": os.path.basename(path), "size": os.path.getsize(path)}
    types, libs, strings = set(), {}, []
    dex_count = 0
    for name, data in apk_entries(path):
        base = name.split("!")[-1]
        if base == "AndroidManifest.xml":
            strings = axml_strings(data)
        elif base.endswith(".dex"):
            dex_count += 1
            types |= dex_types(data)
        elif base.startswith("lib/") and base.endswith(".so"):
            parts = base.split("/")
            abi, lib = parts[1], parts[-1]
            e = elf_info(data)
            libs.setdefault(abi, {})[lib] = {"align": e[1] if e else 0,
                                             "needed": e[2] if e else []}
    info["dex_count"] = dex_count
    info["type_count"] = len(types)
    info["android_types"] = sorted(t for t in types if t.startswith("Landroid/"))
    info["libs"] = {abi: {"count": len(v),
                          "align16k": sum(1 for x in v.values() if x["align"] >= 16384),
                          "names": sorted(v)} for abi, v in libs.items()}
    info["manifest_strings_sample"] = [s for s in strings if s][:400]
    info["processes"] = sorted({s for s in strings if s.startswith(":") or ("." in s and s.count(".") >= 2 and "/" not in s and " " not in s and s[0].islower())})[:80]
    return info, types

if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "types":
        t = set()
        for p in sys.argv[2:]:
            t |= dex_types(open(p, "rb").read())
        print("\n".join(sorted(t)))
    elif cmd == "apk":
        info, _ = summarize(sys.argv[2])
        print(json.dumps(info, ensure_ascii=False, indent=1))
    elif cmd == "diff":
        app_types, app_defined = set(), set()
        for name, data in apk_entries(sys.argv[2]):
            if name.split("!")[-1].endswith(".dex"):
                app_types |= dex_types(data)
                app_defined |= dex_defined(data)
        core = set()
        for p in sys.argv[3:]:
            core |= dex_defined(open(p, "rb").read())
        missing = sorted(t for t in app_types
                         if t.startswith("Landroid/") and t not in core and t not in app_defined)
        print(f"core-defined {len(core)}; app-defined {len(app_defined)}; missing {len(missing)}")
        print("\n".join(missing))
