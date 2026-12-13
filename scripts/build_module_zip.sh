#!/bin/sh
# 领克 08 伪 UWB 通用 Root 模块 - 白名单打包 v2.1.0
#
# 产物：dist/lynk08-uwb-universal-module-v2.1.0.zip
# 只复制显式白名单文件到临时 staging 目录，在 staging 设权限后再打包；
# 绝不修改 module/ 源码目录权限，也不使用无过滤的原生 zip 递归降级。

set -u

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." 2>/dev/null && pwd)
MODULE_DIR="$ROOT_DIR/module"
DIST_DIR="$ROOT_DIR/dist"
MOD_VER=$(sed -n 's/^version=//p' "$MODULE_DIR/module.prop" 2>/dev/null | tr -d '\r' | head -n 1)
[ -n "$MOD_VER" ] || MOD_VER="v2.2.0"
ZIP_NAME="lynk08-uwb-universal-module-${MOD_VER}.zip"
ZIP_PATH="$DIST_DIR/$ZIP_NAME"

die() {
  echo "ERROR: $1" >&2
  exit 1
}

[ -d "$MODULE_DIR" ] || die "module/ not found: $MODULE_DIR"
command -v python3 >/dev/null 2>&1 || die "python3 is required for deterministic whitelist packaging"

# 唯一允许进入发布 ZIP 的文件白名单。
REQUIRED_FILES="
module.prop
customize.sh
service.sh
post-fs-data.sh
uninstall.sh
lib/common.sh
lib/probe.sh
adapters/rom_aosp.sh
adapters/rom_coloros.sh
core/90_lynk_key_guard.sh
core/91_lynk_volkey_guard.sh
core/92_lynk_autokey_guard.sh
assets/hans_wake.dex
"
CR=$(printf '\r')
for rel in $REQUIRED_FILES; do
  [ -f "$MODULE_DIR/$rel" ] || die "missing required file: module/$rel"
done

# 只检查源码，不改权限。
mkdir -p "$DIST_DIR" 2>/dev/null
find "$MODULE_DIR" -type f -name '*.sh' > "$DIST_DIR/.sh_list.$$" 2>/dev/null || die "failed to enumerate module/*.sh"
while IFS= read -r f; do
  [ -n "$f" ] || continue
  sh -n "$f" || die "sh -n failed: $f"
  if grep -q "$CR" "$f" 2>/dev/null; then
    die "CRLF found: $f"
  fi
  if [ "$(head -c 3 "$f" 2>/dev/null | od -An -tx1 | tr -d ' \n')" = "efbbbf" ]; then
    die "UTF-8 BOM found: $f"
  fi
done < "$DIST_DIR/.sh_list.$$"
rm -f "$DIST_DIR/.sh_list.$$"

STAGE_DIR=$(mktemp -d "${TMPDIR:-/tmp}/lynk_zip_stage.XXXXXX") || die "mktemp failed"
cleanup() { rm -rf "$STAGE_DIR"; }
trap cleanup EXIT HUP INT TERM

for rel in $REQUIRED_FILES; do
  target="$STAGE_DIR/$rel"
  mkdir -p "$(dirname "$target")" || die "mkdir staging failed: $rel"
  cp -f "$MODULE_DIR/$rel" "$target" || die "copy staging failed: $rel"
done

# 在 staging 固定目录/文件权限，源码目录保持不变。
find "$STAGE_DIR" -type d -exec chmod 0755 {} \; 2>/dev/null
for rel in $REQUIRED_FILES; do
  case "$rel" in
    *.sh) chmod 0755 "$STAGE_DIR/$rel" ;;
    *) chmod 0644 "$STAGE_DIR/$rel" ;;
  esac
done

mkdir -p "$DIST_DIR" 2>/dev/null
rm -f "$ZIP_PATH"

python3 - "$STAGE_DIR" "$ZIP_PATH" "$REQUIRED_FILES" <<'PY'
import os
import stat
import sys
import zipfile

stage_dir, zip_path, required_text = sys.argv[1], sys.argv[2], sys.argv[3]
allowed = [line.strip() for line in required_text.splitlines() if line.strip()]
with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for rel in sorted(allowed):
        full = os.path.join(stage_dir, rel)
        if not os.path.isfile(full):
            raise SystemExit("staging missing: " + rel)
        mode = 0o755 if rel.endswith(".sh") else 0o644
        info = zipfile.ZipInfo(rel, date_time=(2024, 1, 1, 0, 0, 0))
        info.external_attr = (stat.S_IFREG | mode) << 16
        info.compress_type = zipfile.ZIP_DEFLATED
        with open(full, "rb") as fh:
            zf.writestr(info, fh.read())
print("packed %d whitelist files via staging" % len(allowed))
PY
[ $? -eq 0 ] || die "python3 whitelist packaging failed"

[ -s "$ZIP_PATH" ] || die "zip not generated: $ZIP_PATH"

python3 - "$ZIP_PATH" "$REQUIRED_FILES" <<'PY'
import stat
import sys
import zipfile

zip_path, required_text = sys.argv[1], sys.argv[2]
required = [line.strip() for line in required_text.splitlines() if line.strip()]
with zipfile.ZipFile(zip_path) as zf:
    names = zf.namelist()
    if sorted(names) != sorted(required):
        extra = sorted(set(names) - set(required))
        missing = sorted(set(required) - set(names))
        raise SystemExit("zip manifest mismatch; extra=%r missing=%r" % (extra, missing))
    for name in names:
        mode = (zf.getinfo(name).external_attr >> 16) & 0o777
        want = 0o755 if name.endswith(".sh") else 0o644
        if mode != want:
            raise SystemExit("bad zip mode for %s: %o != %o" % (name, mode, want))
        data = zf.read(name)
        if name.endswith(".sh"):
            if b"\r" in data:
                raise SystemExit("CRLF in zip entry: " + name)
            if data.startswith(b"\xef\xbb\xbf"):
                raise SystemExit("BOM in zip entry: " + name)
print("zip verify OK: %d whitelist entries" % len(names))
PY
[ $? -eq 0 ] || die "zip self-check failed"

echo "OK: $ZIP_PATH"
ls -lh "$ZIP_PATH" 2>/dev/null
exit 0
