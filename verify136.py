import pathlib, sys
ok=[]
def chk(name, cond): ok.append((name, bool(cond)))
p=pathlib.Path("src/java-framework/src/android/graphics/Paint.java").read_text()
chk("getTextRunAdvances char[] real", "runCharAdvance(new String(p0), p1, p2, p3, p4, p2, p6, p7)" in p)
chk("getTextRunAdvances CharSequence real", "getTextRunAdvances(java.lang.CharSequence" in p)
chk("getRunCharacterAdvance real", p.count("runCharAdvance(")>=5)
chk("no zero stub getTextRunAdvances", "getTextRunAdvances(char[] p0, int p1, int p2, int p3, int p4, boolean p5, float[] p6, int p7) { return 0f; }" not in p)
c=pathlib.Path("src/translation-layer-next/husk-tl-dvm-graphics.c").read_text()
chk("txBreak kern", "kCTKernAttributeName" in c.split("G_txBreak")[1][:800])
chk("txBounds inkless fallback", "inkless runs" in c)
chk("version 1.0.36 plist", "1.0.36" in pathlib.Path("src/app/ZCDroid/Info.plist").read_text())
chk("build 37 gate", '"37"' in pathlib.Path("scripts/zcdroid_package.sh").read_text())
bad=[n for n,v in ok if not v]
print(f"{len(ok)-len(bad)}/{len(ok)} passed"); [print("FAIL",b) for b in bad]
sys.exit(1 if bad else 0)
