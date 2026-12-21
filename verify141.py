import pathlib, sys
ok=[]
def chk(name, cond): ok.append((name, bool(cond)))
def rd(p): return pathlib.Path(p).read_text(errors="replace")

ih = rd("src/translation-layer-next/husk-tl-dvm-internal.h")
chk("tl_nsstring helper", "tl_nsstring" in ih and "NSISOLatin1StringEncoding" in ih)
chk("tl_nsappend helper", "tl_nsappend" in ih)
nt = rd("src/translation-layer-next/husk-tl-dvm-notify.m")
chk("N_post nil-safe rid", "NSString *rid = tl_nsstring(idc);" in nt)
chk("N_post catId nil-safe", "tl_nsappend(@\"husk-\", rid)" in nt)
for f in ["husk-tl-dvm-camera.m","husk-tl-dvm-extractor.m","husk-tl-dvm-mediaplayer.m","husk-tl-dvm-notify.m","husk-tl-dvm-web.m"]:
    chk(f"no raw stringWithUTF8String {f}", "stringWithUTF8String" not in rd(f"src/translation-layer-next/{f}"))
chk("version 1.0.41 plist", "1.0.41" in rd("src/app/ZCDroid/Info.plist"))
chk("build 42 gate", '"42"' in rd("scripts/zcdroid_package.sh"))

# filled after subagent integration
gles = "".join(rd(f"src/translation-layer-next/husk-tl-dvm-gles{v}.c") for v in (30, 31, 32))
for sym in ["glGetBufferPointerv","glGetUniformIndices","glMapBufferRange","glTransformFeedbackVaryings","glCreateShaderProgramv","glGetDebugMessageLog"]:
    chk(f"gles {sym}", sym in gles)
chk("retriever handwritten", "extractMetadata" in rd("src/java-framework/src/android/media/MediaMetadataRetriever.java"))
chk("mediadrm handwritten", "isCryptoSchemeSupported" in rd("src/java-framework/src/android/media/MediaDrm.java"))
chk("location handwritten", "distanceTo" in rd("src/java-framework/src/android/location/Location.java"))
ndk = rd("src/translation-layer-next/husk-tl-ndk-media.c")
for sym in ["AImageDecoder", "AImageReader", "ACameraManager"]:
    chk(f"ndk {sym}", sym in ndk)

bad=[n for n,v in ok if not v]
print(f"{len(ok)-len(bad)}/{len(ok)} passed"); [print("FAIL",b) for b in bad]
sys.exit(1 if bad else 0)
