#!/usr/bin/env python3
"""Method-level gap analysis: android/* methods referenced by an APK but
not defined in the core framework dexes (class exists, method missing ->
NoSuchMethodError at runtime). Usage:
  dex_methods.py <apk> <core-dex...>
"""
import sys, struct
sys.path.insert(0, ".")
from dex_types import apk_entries, dex_defined

class Dex:
    def __init__(self, data):
        self.d = data
        def u32(o): return struct.unpack_from("<I", data, o)[0]
        self.u32 = u32
        self.string_off = u32(0x3C)
        self.type_off = u32(0x44)
        self.proto_off = u32(0x4C)
        self.method_size = u32(0x58)
        self.method_off = u32(0x5C)
        self.class_size, self.class_off = u32(0x60), u32(0x64)
    def uleb(self, off):
        r = s = 0
        while True:
            b = self.d[off]; off += 1
            r |= (b & 0x7F) << s
            if not (b & 0x80): return r, off
            s += 7
    def string(self, idx):
        off = self.u32(self.string_off + idx * 4)
        _, off = self.uleb(off)
        end = self.d.index(b"\x00", off)
        return self.d[off:end].decode("utf-8", "replace")
    def type(self, idx):
        return self.string(self.u32(self.type_off + idx * 4))
    def proto(self, idx):
        p = self.proto_off + idx * 12
        ret = self.type(self.u32(p + 4))
        params_off = self.u32(p + 8)
        params = []
        if params_off:
            n = struct.unpack_from("<I", self.d, params_off)[0]
            for i in range(n):
                params.append(self.type(struct.unpack_from("<H", self.d, params_off + 4 + i * 2)[0]))
        return "(" + "".join(params) + ")" + ret
    def method_ref(self, idx):
        p = self.method_off + idx * 8
        class_idx = struct.unpack_from("<H", self.d, p)[0]
        proto_idx = struct.unpack_from("<H", self.d, p + 2)[0]
        name_idx = self.u32(p + 4)
        return (self.type(class_idx), self.string(name_idx), self.proto(proto_idx))
    def referenced_methods(self):
        return {self.method_ref(i) for i in range(self.method_size)}
    def defined_methods(self):
        out = set()
        for i in range(self.class_size):
            p = self.class_off + i * 32
            class_idx = self.u32(p)
            data_off = self.u32(p + 24)
            if not data_off: continue
            cls = self.type(class_idx)
            off = data_off
            static_n, off = self.uleb(off)
            instance_n, off = self.uleb(off)
            direct_n, off = self.uleb(off)
            virtual_n, off = self.uleb(off)
            for _ in range(static_n + instance_n):
                _, off = self.uleb(off); _, off = self.uleb(off)
            midx = 0
            for _ in range(direct_n):
                delta, off = self.uleb(off); midx += delta
                _, off = self.uleb(off); _, off = self.uleb(off)
                out.add((cls,) + self.method_ref(midx)[1:])
            midx = 0
            for _ in range(virtual_n):
                delta, off = self.uleb(off); midx += delta
                _, off = self.uleb(off); _, off = self.uleb(off)
                out.add((cls,) + self.method_ref(midx)[1:])
        return out

    def hierarchy(self):
        """class -> (superclass, [interfaces]) from class_defs."""
        out = {}
        for i in range(self.class_size):
            p = self.class_off + i * 32
            cls = self.type(self.u32(p))
            super_idx = self.u32(p + 8)
            interfaces_off = self.u32(p + 12)
            sup = self.type(super_idx) if super_idx != 0xFFFFFFFF else None
            ifs = []
            if interfaces_off:
                n = struct.unpack_from("<I", self.d, interfaces_off)[0]
                for j in range(n):
                    ifs.append(self.type(struct.unpack_from("<H", self.d, interfaces_off + 4 + j * 2)[0]))
            out[cls] = (sup, ifs)
        return out

if __name__ == "__main__":
    app_refs, app_defined, hier = set(), set(), {}
    for name, data in apk_entries(sys.argv[1]):
        if name.split("!")[-1].endswith(".dex"):
            dx = Dex(data)
            app_refs |= dx.referenced_methods()
            app_defined |= dx.defined_methods()
            hier.update(dx.hierarchy())
    core_defined = set()
    for p in sys.argv[2:]:
        dx = Dex(open(p, "rb").read())
        core_defined |= dx.defined_methods()
        hier.update(dx.hierarchy())
    defined_by_class = {}
    for c, n, pr in core_defined | app_defined:
        defined_by_class.setdefault(c, set()).add((n, pr))
    def resolved(cls, name, proto):
        seen, stack = set(), [cls]
        while stack:
            c = stack.pop()
            if c in seen or c is None: continue
            seen.add(c)
            if (name, proto) in defined_by_class.get(c, ()): return True
            sup, ifs = hier.get(c, (None, []))
            stack.append(sup); stack.extend(ifs)
        return False
    missing = sorted(m for m in app_refs
                     if m[0].startswith("Landroid/") and not resolved(*m))
    by_class = {}
    for c, n, pr in missing:
        by_class.setdefault(c, []).append(n + pr)
    print(f"core-defined methods {len(core_defined)}; missing android methods {len(missing)} in {len(by_class)} classes")
    for c in sorted(by_class, key=lambda c: -len(by_class[c])):
        ms = by_class[c]
        print(f"{c}  ({len(ms)}): " + ", ".join(ms[:12]) + (" ..." if len(ms) > 12 else ""))
