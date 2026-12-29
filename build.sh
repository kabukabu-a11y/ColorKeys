#!/usr/bin/env bash
# Manual build (no Gradle / no GitHub): aapt2 + aidl + javac + d8 + zipalign + apksigner.
set -euo pipefail
cd "$(dirname "$0")"
export PATH="${JAVA_HOME:-$HOME/workspace/tools/jdk}/bin:$PATH"
BT="${ANDROID_BUILD_TOOLS:-$HOME/workspace/tools/android-sdk/android-15}"
ANDROID_JAR="${ANDROID_JAR:-$HOME/workspace/gboard-glass/sdk/android-35/android.jar}"
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT"/{gen,classes,dex,deps}

# dependency classes
for aar in deps/*.aar; do
  name=$(basename "$aar" .aar)
  mkdir -p "$OUT/deps/$name"
  (cd "$OUT/deps/$name" && unzip -oq "../../../$aar" classes.jar)
done
# NOTE: shizuku api/provider alone are NOT enough. Gradle would pull their
# transitive deps dev.rikka.shizuku:aidl (moe.shizuku.server.* interfaces)
# and :shared (ShizukuApiConstants); this manual build must list all four.
# Without aidl the app crashes at startup as soon as the Shizuku manager
# delivers the binder (Shizuku.onBinderReceived -> IShizukuService$Stub
# -> NoClassDefFoundError). All four are 13.1.5 from Maven Central.
DEPS_CP="$OUT/deps/shizuku-api/classes.jar:$OUT/deps/shizuku-provider/classes.jar:$OUT/deps/shizuku-aidl/classes.jar:$OUT/deps/shizuku-shared/classes.jar:$OUT/deps/liquidglass/classes.jar:$OUT/deps/dynamicanimation/classes.jar:$OUT/deps/androidx-core/classes.jar:deps/collection.jar:deps/annotation.jar:deps/lifecycle-common.jar:deps/arch-core-common.jar:$OUT/deps/lifecycle-runtime/classes.jar:$OUT/deps/versionedparcelable/classes.jar:$OUT/deps/libsu-core/classes.jar:$OUT/deps/libsu-service/classes.jar:$OUT/deps/libadb/classes.jar:$OUT/deps/spake2/classes.jar:deps/bcprov.jar:deps/bcpkix.jar:deps/bcutil.jar"

# liquidglass references androidx.dynamicanimation (SpringAnimation
# etc.); its transitive collection/core/annotation must be bundled
# too, or the glass pill dies with NoClassDefFoundError. The dex
# guard below once hid this: ^L(android also matches Landroidx.

# AIDL
"$BT/aidl" -Iapp/src/main/aidl -o"$OUT/gen" \
  app/src/main/aidl/com/kabukabu/colorkeys/IActionCallback.aidl
"$BT/aidl" -Iapp/src/main/aidl -o"$OUT/gen" \
  app/src/main/aidl/com/kabukabu/colorkeys/IKeyService.aidl

# resources
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT/gen" \
  --version-code 25 --version-name 0.6.2 \
  -o "$OUT/unsigned.apk" "$OUT/res.zip"

# Regression guard: AAR manifests are NOT merged by this manual build.
# The shizuku-provider AAR normally contributes the API_V23 permission
# and V3_SUPPORT meta-data; without them the Shizuku manager never
# delivers the binder and the app stays "Shizuku未検知" forever.
# They are declared by hand in AndroidManifest.xml -- fail loudly if
# they ever disappear.
MANIFEST_DUMP=$("$BT/aapt2" dump xmltree "$OUT/unsigned.apk" --file AndroidManifest.xml)
grep -q 'moe.shizuku.manager.permission.API_V23' <<<"$MANIFEST_DUMP"
grep -q 'moe.shizuku.client.V3_SUPPORT' <<<"$MANIFEST_DUMP"

# The liquidglass AAR references com.qmdeve.liquidglass.R$raw but ships no
# R class (Gradle normally generates it). Without this the app dies with
# NoClassDefFoundError as soon as the glass pill binds. Generate it with
# the resource id aapt2 just assigned to the copied shader.
RAW_ID=$(grep -o 'liquidglass_effect=0x[0-9a-fA-F]*' \
  "$OUT/gen/com/kabukabu/colorkeys/R.java" | cut -d= -f2)
test -n "$RAW_ID"
mkdir -p "$OUT/gen/com/qmdeve/liquidglass"
cat > "$OUT/gen/com/qmdeve/liquidglass/R.java" <<EOF
package com.qmdeve.liquidglass;
public final class R {
    public static final class raw {
        public static final int liquidglass_effect = $RAW_ID;
    }
}
EOF

# androidx-core likewise ships no R class; generate it from its
# R.txt so core classes referencing R$* resolve. The values are
# not merged resources -- the only core entry point used here is
# ViewCompat (via dynamicanimation), which reads no resources.
mkdir -p "$OUT/gen/androidx/core"
python3 - "$OUT/gen/androidx/core/R.java" <<'PYEOF'
import sys, zipfile, collections
fields = collections.defaultdict(list)
with zipfile.ZipFile("deps/androidx-core.aar") as z:
    for line in z.read("R.txt").decode().splitlines():
        parts = line.split()
        if len(parts) == 4 and parts[0] == "int":
            fields[parts[1]].append((parts[2], parts[3]))
        elif len(parts) >= 4 and parts[0] == "int[]":
            fields[parts[1]].append((parts[2], None))
out = ["package androidx.core;", "public final class R {"]
for cls in sorted(fields):
    out.append("    public static final class %s {" % cls)
    for name, val in fields[cls]:
        if val is None:
            out.append("        public static final int[] %s = new int[0];" % name)
        else:
            out.append("        public static final int %s = %s;" % (name, val))
    out.append("    }")
out.append("}")
open(sys.argv[1], "w").write("\n".join(out) + "\n")
PYEOF

# compile
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -g:none -source 8 -target 8 -encoding UTF-8 \
  -cp "$ANDROID_JAR:$DEPS_CP" \
  -d "$OUT/classes" @"$OUT/sources.txt"

# dex (app classes + dependency jars)
(cd "$OUT/classes" && jar cf ../app-classes.jar .)
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" \
  "$OUT/app-classes.jar" \
  "$OUT/deps/shizuku-api/classes.jar" \
  "$OUT/deps/shizuku-provider/classes.jar" \
  "$OUT/deps/shizuku-aidl/classes.jar" \
  "$OUT/deps/shizuku-shared/classes.jar" \
  "$OUT/deps/liquidglass/classes.jar" \
  "$OUT/deps/dynamicanimation/classes.jar" \
  "$OUT/deps/androidx-core/classes.jar" \
  "deps/collection.jar" \
  "deps/annotation.jar" \
  "deps/lifecycle-common.jar" \
  "deps/arch-core-common.jar" \
  "$OUT/deps/lifecycle-runtime/classes.jar" \
  "$OUT/deps/versionedparcelable/classes.jar" \
  "$OUT/deps/libsu-core/classes.jar" \
  "$OUT/deps/libsu-service/classes.jar" \
  "$OUT/deps/libadb/classes.jar" \
  "$OUT/deps/spake2/classes.jar" \
  "deps/bcprov.jar" \
  "deps/bcpkix.jar" \
  "deps/bcutil.jar"

# Regression guard: every non-framework class referenced by the dex must
# actually be defined in it. This is what bit v0.3.1: the dex referenced
# moe.shizuku.server.IShizukuService etc. but defined none of them, so the
# app died with NoClassDefFoundError the moment the binder arrived.
DEFINED=$("$BT/dexdump" "$OUT/dex/classes.dex" 2>/dev/null \
  | awk -F"'" '/Class descriptor/{print $2}' | sort -u)
REFS=$(strings "$OUT/dex/classes.dex" | grep -oE 'L[a-zA-Z0-9_$]+(/[a-zA-Z0-9_$]+)+;' | sort -u)
MISSING=$(comm -23 <(echo "$REFS") <(echo "$DEFINED") \
  | grep -vE '^L(android/|java/|javax/|kotlin/|dalvik/|sun/|jdk/|org/xml/|org/xmlpull/|org/json/|org/w3c/|com/android/)' \
  | grep -vE '^(LL|Lorg/bouncycastle/)' || true)
# BouncyCastle (wireless pairing) ships string references to optional
# classes it does not bundle; those are not load-time references, so
# they are excluded from this guard. Our own + Shizuku/libsu/libadb
# classes remain fully checked.
if [ -n "$MISSING" ]; then
  echo "ERROR: classes referenced but not defined in dex:" >&2
  echo "$MISSING" >&2
  exit 1
fi

# package
cp "$OUT/unsigned.apk" "$OUT/app.apk"
(cd "$OUT/dex" && zip -q ../app.apk classes.dex)
# libsu RootService needs its bootstrap jar as an asset; spake2
# (wireless pairing) needs its native libs. The manual build does
# not merge AAR assets/jni, so add them by hand.
mkdir -p "$OUT/pkg/assets" "$OUT/pkg/lib"
(cd "$OUT/pkg" && unzip -oq ../../deps/libsu-service.aar assets/main.jar)
(cd "$OUT/pkg" && unzip -oq ../../deps/spake2.aar 'jni/*' && mv jni/* lib/ && rmdir jni)
(cd "$OUT/pkg" && zip -qr ../app.apk assets lib)
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/aligned.apk"

# sign with a local key (created once, kept out of the project/repo;
# password lives in a file outside the project tree)
KS="$HOME/workspace/coloros-keys-signing.jks"
PASS_FILE="$HOME/workspace/coloros-keys-signing.pass"
if [ ! -f "$PASS_FILE" ]; then
  head -c 24 /dev/urandom | base64 | tr -d '\n' > "$PASS_FILE"
  chmod 600 "$PASS_FILE"
fi
KS_PASS=$(cat "$PASS_FILE")
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias colorkeys -keyalg EC -groupname secp256r1 \
    -validity 10950 -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=ColorKeys" >/dev/null 2>&1
fi
mkdir -p "$HOME/workspace/your_files"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias colorkeys \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$HOME/workspace/your_files/ColorKeys-0.6.2.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$HOME/workspace/your_files/ColorKeys-0.6.2.apk" | head -3
ls -la "$HOME/workspace/your_files/ColorKeys-0.6.2.apk"
