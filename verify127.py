#!/usr/bin/env python3
"""ZC Droid core 1.0.27 static verification: startup performance.

Trigger (Jonny, 2026-12-20 17:07 CST): Android apps open again on 1.0.26
but load slower than before. 1.0.23-1.0.26 added per-call and per-class
work on the startup path; 1.0.27 removes the cost without touching the
regression fixes:

- dispatch: dvm_call_inner fast path (header present + owner cache valid
  -> straight to the resolved call; the declaring_class/dex-index test
  is tl_art_resolve's own, so guest header rewrites still re-resolve);
- header resolution: class-table slot arithmetic (O(1)) before the
  by-index scan, resolve cache 1024 -> 4096;
- header ranges: lazy sort + binary search behind the seqlock memo;
- arena: no memset (bump-only over freshly committed zero pages),
  relaxed atomics on the conversion paths;
- class header build: mirror compression once per class, one range
  lock for both tables, constructor test by first character;
- gap ledger: hash index with lock-free probes (was mutex + linear
  strcmp scan per note, and dvm_throw notes on every gap-class throw);
- reflection: Field/Executable/ArtField slot resolutions cached per
  class (was 6-7 hierarchy walks per reflected member);
- virtual dispatch: one-entry inline cache per method reference
  (seqlock-guarded), pointer-equality shortcuts in the lookup loops;
- /proc/self/maps: text cached per library-set generation.

Regression points that must NOT move (asserted below): RegisterNatives
writeback stays non-initializing, field headers stay 4-aligned in the
range check, the resolve cache keeps atomic h-last publication, the
tl_art_resolve name/sig guard stays, backup copy resolution keeps its
mincore + slot cross-check, VarHandle keeps arena guard + field
realness check. Device behaviour is Jonny's to confirm.
"""
import os, sys

ROOT = os.path.dirname(os.path.abspath(__file__))
TL = os.path.join(ROOT, "src", "translation-layer-next")
fails = []
passes = 0

def check(name, ok, detail=""):
    global passes
    if ok:
        passes += 1
        print(f"PASS {name}")
    else:
        fails.append(name)
        print(f"FAIL {name} {detail}")

def read(p):
    with open(p, encoding="utf-8", errors="replace") as f:
        return f.read()

art = read(os.path.join(TL, "husk-tl-art.c"))
dvm = read(os.path.join(TL, "husk-tl-dvm.c"))
nat = read(os.path.join(TL, "husk-tl-dvm-natives.c"))
gap = read(os.path.join(TL, "husk-tl-gap.c"))
ld = read(os.path.join(TL, "husk-tl-ld.c"))

# --- dispatch fast path, semantics preserved
check("dispatch fast path present", "m->art_impl == m && m->art_dc == h->declaring_class && m->art_idx == h->dex_method_index" in dvm)
check("fast path keeps dc fixup idx condition", "m->idx == h->dex_method_index) h->declaring_class = tl_compress" in dvm)
check("slow path still resolves", dvm.count("tl_art_resolve(m, h)") >= 2)
check("hooked entry still quick-calls", "return tl_quick_call(entry, h, m, self, params, ret);" in dvm)
check("resolve name/sig guard kept", "strcmp(impl->name, owner->name) || strcmp(impl->sig, owner->sig)" in art)
check("resolve owner cache kept", "owner->art_impl && owner->art_dc == h->declaring_class" in art)

# --- O(1) header resolution
check("method table arithmetic", "method_from_table" in art and "m->art == h && m->idx == h->dex_method_index" in art)
check("field table arithmetic", "field_from_table" in art and "f->art == h && f->idx == h->dex_field_index" in art)
check("scan fallback kept", "method_by_idx(dc_cls, idx)" in art and "field_by_idx(dc_cls, h->dex_field_index)" in art)
check("resolve cache 4096", "cache[4096]" in art and "& 4095" in art)
check("resolve cache atomic publish kept", "atomic_store_explicit(&cache[slot].h, (uintptr_t)h, memory_order_release)" in art)

# --- ranges: binary search, alignment untouched
check("range binary search", "g_ranges_sorted" in art and "range_cmp" in art)
check("range pair add", "range_add_pair" in art)
check("method headers 8-aligned", "range_has(p, sizeof(tl_art_method), 7)" in art)
check("field headers 4-aligned", "range_has(p, sizeof(tl_art_field), 3)" in art)
check("range memo seqlock kept", "memo_seq" in art and "memory_order_acq_rel" in art)

# --- arena
check("arena memset removed", "memset(p, 0, n)" not in art)
check("arena relaxed fetch_add", "atomic_fetch_add_explicit(&g_arena_used, n, memory_order_relaxed)" in art)
check("arena bump-only rationale", "bump-only" in art)

# --- header build cost
check("mirror compress once per class", "uint32_t dc = tl_compress(c->jc->mirror);" in art)
check("ctor first-char test", "m->name[0] == '<'" in art)

# --- registration semantics untouched (1.0.24 fix)
check("register writeback noinit kept", "tl_art_register_native" in art and "impl->jni_looked = true" in art)
check("register via guest stub kept", "g_stub_register_native" in art)
check("backup copy mincore kept", "mincore((void *)base" in art)
check("varhandle arena guard kept", "tl_art_field_is_real" in dvm)

# --- gap ledger
check("gap hash index", "GAP_HASH_SIZE 1024" in gap and "gap_hash" in gap)
check("gap lock-free probe", "atomic_load_explicit(&g_hash[slot], memory_order_acquire)" in gap)
check("gap slot release publish", "atomic_store_explicit(&g_hash[slot], g_ngap + 1, memory_order_release)" in gap)
check("gap no linear scan", "for (int i = 0; i < g_ngap; i++) {\n        if (!strcmp(g_gap[i].cat" not in gap)
check("throw pointer fast check", 'cls == "java/lang/NoSuchMethodError"' in dvm)

# --- reflection slot caches
check("field slots cached", "field_slots_for" in nat and "g_fslots" in nat)
check("exe slots cached", "exe_slots_for" in nat and "g_eslots" in nat)
check("exe slots scratch fallback", "_Thread_local exe_slots scratch" in nat)
check("artfield slots cached", "artfield_slots_for" in nat)
check("make_field uses cache", "fs->artField" in nat)
check("make_executable uses cache", "es->artMethod" in nat)
check("field set name-first", '!strcmp(f->name, "accessFlags") && !strcmp(f->cls->name, "java/lang/Class")' in nat)

# --- virtual dispatch inline cache
check("mref inline cache", "ic_seq" in dvm and "ic_lookup" in dvm and "ic_store" in dvm)
check("ic seqlock store", "atomic_fetch_add_explicit(&r->ic_seq, 1, memory_order_release)" in dvm)
check("vtab pointer shortcut", "dc->vtab[target->vidx]->name == r->name" in dvm)
check("find_virtual pointer shortcut", "m->name != name && strcmp(m->name, name)" in dvm)

# --- maps cache
check("maps cache present", "g_maps_text" in ld and "maps_key" in ld)
check("maps key under G.lock", "pthread_mutex_lock(&G.lock);\n    long key = maps_key();" in ld)

# --- version surface
plist = read(os.path.join(ROOT, "src/app/ZCDroid/Info.plist"))
check("plist 1.0.27", "<string>1.0.27</string>" in plist)
check("plist build 28", "<key>CFBundleVersion</key>\n\t<string>28</string>" in plist)
pkg = read(os.path.join(ROOT, "scripts/zcdroid_package.sh"))
check("package gate 1.0.27", '"1.0.27"' in pkg and '"28"' in pkg)
wf = read(os.path.join(ROOT, ".github/workflows/zcdroid.yml"))
check("workflow 1.0.27", "zcdroid-1.0.27" in wf and "ZCDroid-1.0.27.ipa" in wf)
check("notes time first line", "更新时间：2026-12-20" in wf)
for banned in ("一个木函", "欲火"):
    check(f"notes free of banned name {banned}", banned not in wf)

print(f"\n{passes} passed, {len(fails)} failed")
sys.exit(1 if fails else 0)
