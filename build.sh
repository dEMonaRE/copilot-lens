#!/usr/bin/env bash
# build.sh - copilot-lens derleme scripti
# JDK 17+ gerekir. jtokkit'i Maven Central'dan jar olarak indirir.
# Jar dosyasini gizli ara adla indirir (Windows file-association prompt'unu onler),
# sonra .jar uzantisi ile yeniden adlandirir.

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJECT_ROOT"

LIB_DIR="$PROJECT_ROOT/lib"
SRC_DIR="$PROJECT_ROOT/src"
OUT_DIR="$PROJECT_ROOT/out"

JTOKKIT_VERSION="1.1.0"
JTOKKIT_FINAL="$LIB_DIR/jtokkit-${JTOKKIT_VERSION}.jar"
# Gecici indirme adlari: ".jar" icermez, Windows bunlari tetiklemez
JTOKKIT_TMP="$LIB_DIR/.jtokkit-${JTOKKIT_VERSION}.download"

# gson: VS Code chat session ve Copilot CLI JSON'larini okumak icin.
GSON_VERSION="2.11.0"
GSON_FINAL="$LIB_DIR/gson-${GSON_VERSION}.jar"
GSON_TMP="$LIB_DIR/.gson-${GSON_VERSION}.download"

# error_prone_annotations: gson 2.11.0 @InlineMe annotation referansi.
# gson bunu compile-scope dependency olarak isaretliyor; classpath'te olmazsa
# javac "Cannot find annotation method 'replacement()' in type 'InlineMe'" gibi
# 6 uyari uretiyor. JAR sadece annotation, runtime kodu yok (~17 KB).
ERROR_PRONE_ANN_VERSION="2.18.0"
ERROR_PRONE_ANN_FINAL="$LIB_DIR/error_prone_annotations-${ERROR_PRONE_ANN_VERSION}.jar"
ERROR_PRONE_ANN_TMP="$LIB_DIR/.error_prone_annotations-${ERROR_PRONE_ANN_VERSION}.download"

MAVEN_REPO="https://repo1.maven.org/maven2/com/knuddels/jtokkit"
GSON_REPO="https://repo1.maven.org/maven2/com/google/code/gson/gson"
EPA_REPO="https://repo1.maven.org/maven2/com/google/errorprone/error_prone_annotations"

echo "==> JDK kontrol"
if [[ -n "${JAVA_HOME:-}" ]] && [[ -x "$JAVA_HOME/bin/javac" ]]; then
    JAVAC="$JAVA_HOME/bin/javac"
elif command -v javac >/dev/null 2>&1; then
    JAVAC="javac"
else
    echo "X javac bulunamadi. JDK 17+ kurulu olmali." >&2
    exit 1
fi

JAVA_VERSION=$("$JAVAC" -version 2>&1 | head -1 | awk '{print $2}')
echo "OK $JAVA_VERSION (${JAVAC})"

if "$JAVAC" --release 21 -version >/dev/null 2>&1; then
    RELEASE_TARGET=21
elif "$JAVAC" --release 17 -version >/dev/null 2>&1; then
    RELEASE_TARGET=17
else
    echo "X JDK 17+ gerekli." >&2
    exit 1
fi
echo "OK --release $RELEASE_TARGET"

echo "==> lib/ dizini"
mkdir -p "$LIB_DIR"

if [[ -f "$JTOKKIT_FINAL" ]]; then
    echo "OK jtokkit zaten mevcut, atlaniyor: $JTOKKIT_FINAL"
else
    echo "==> jtokkit-${JTOKKIT_VERSION} indiriliyor (.tmp uzantisi ile)"
    # 1) Gecici .download uzantisi ile indir (.jar tetiklemez)
    if ! curl -fL --retry 3 --connect-timeout 10 --silent --show-error \
        -o "$JTOKKIT_TMP" \
        "${MAVEN_REPO}/${JTOKKIT_VERSION}/jtokkit-${JTOKKIT_VERSION}.jar"; then
        echo "X Indirme basarisiz. Internet baglantisini kontrol edin." >&2
        rm -f "$JTOKKIT_TMP"
        exit 1
    fi

    # 2) Atomik rename: .download -> .jar (Windows sadece son islemi gorur)
    mv "$JTOKKIT_TMP" "$JTOKKIT_FINAL"

    # 3) Boyut dogrulamasi (bos/kucuk dosyayi reddet)
    SIZE=$(stat -c %s "$JTOKKIT_FINAL" 2>/dev/null || stat -f %z "$JTOKKIT_FINAL" 2>/dev/null || echo 0)
    if [[ "$SIZE" -lt 100000 ]]; then
        echo "X Indirilen dosya cok kucuk ($SIZE bytes). Muhtemelen hatali." >&2
        rm -f "$JTOKKIT_FINAL"
        exit 1
    fi
    echo "OK jtokkit indirildi ($SIZE bytes)"
fi

# gson zorunlu: CLI ve chat session kayitlari onunla okunur.
if [[ -f "$GSON_FINAL" ]]; then
    echo "OK gson zaten mevcut, atlaniyor: $GSON_FINAL"
else
    echo "==> gson-${GSON_VERSION} indiriliyor (.tmp uzantisi ile)"
    if ! curl -fL --retry 3 --connect-timeout 10 --silent --show-error \
        -o "$GSON_TMP" \
        "${GSON_REPO}/${GSON_VERSION}/gson-${GSON_VERSION}.jar"; then
        echo "X gson indirilemedi." >&2
        rm -f "$GSON_TMP"
        exit 1
    else
        mv "$GSON_TMP" "$GSON_FINAL"
        SIZE=$(stat -c %s "$GSON_FINAL" 2>/dev/null || stat -f %z "$GSON_FINAL" 2>/dev/null || echo 0)
        if [[ "$SIZE" -lt 100000 ]]; then
            echo "X gson dosyasi cok kucuk ($SIZE bytes). Muhtemelen hatali." >&2
            rm -f "$GSON_FINAL"
            exit 1
        else
            echo "OK gson indirildi ($SIZE bytes)"
        fi
    fi
fi

# Jar indirici (atomik rename + boyut kontrolu).
download_jar() {
    local final="$1" tmp="$2" url="$3" min_size="$4" label="$5"
    if [[ -f "$final" ]]; then
        echo "OK ${label} zaten mevcut, atlaniyor: $final"
        return 0
    fi
    echo "==> ${label} indiriliyor (.tmp uzantisi ile)"
    if ! curl -fL --retry 3 --connect-timeout 10 --silent --show-error \
        -o "$tmp" "$url"; then
        echo "X ${label} indirilemedi." >&2
        rm -f "$tmp"
        return 1
    fi
    mv "$tmp" "$final"
    local size
    size=$(stat -c %s "$final" 2>/dev/null || stat -f %z "$final" 2>/dev/null || echo 0)
    if [[ "$size" -lt "$min_size" ]]; then
        echo "X ${label} dosyasi cok kucuk ($size bytes)." >&2
        rm -f "$final"
        return 1
    fi
    echo "OK ${label} indirildi ($size bytes)"
}

# error_prone_annotations: gson @InlineMe uyarilarini susturmak icin zorunlu.
# Indirilemezse uyari cikar ama build devam eder (JAR zaten lib/ icindeyse skip).
download_jar "$ERROR_PRONE_ANN_FINAL" "$ERROR_PRONE_ANN_TMP" \
    "${EPA_REPO}/${ERROR_PRONE_ANN_VERSION}/error_prone_annotations-${ERROR_PRONE_ANN_VERSION}.jar" \
    1000 "error_prone_annotations ${ERROR_PRONE_ANN_VERSION}" || true

echo "==> Kaynak kodlar derleniyor"
mkdir -p "$OUT_DIR"

# Classpath: jtokkit + gson; error_prone_annotations yalniz uyari bastirma icin.
CP="$JTOKKIT_FINAL:$GSON_FINAL"
[[ -f "$ERROR_PRONE_ANN_FINAL" ]] && CP="$CP:$ERROR_PRONE_ANN_FINAL"

# Use bash's globstar instead of `find` — avoids Windows' find.exe
# shadowing the GNU one when System32 appears earlier in PATH.
shopt -s globstar nullglob
SOURCES=("$SRC_DIR"/**/*.java)

"$JAVAC" -d "$OUT_DIR" \
         -cp "$CP" \
         --release "$RELEASE_TARGET" \
         -encoding UTF-8 \
         -Xlint:all \
         "${SOURCES[@]}"

echo "OK Derleme basarili"
echo ""
echo "Cikti: $OUT_DIR/"
echo ""
echo "Test calistirma:"
echo "  $PROJECT_ROOT/copilot-lens.sh --help"
echo ""
echo "Sistem PATH'ine eklemek icin: ./install.sh"
