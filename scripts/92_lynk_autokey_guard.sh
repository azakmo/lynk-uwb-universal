#!/system/bin/sh
# 旧版脚本入口兼容壳：v2.1.0 起唯一实现位于 module/core/92_lynk_autokey_guard.sh。
# 保留此文件仅避免历史路径误执行旧专机代码；请勿在此复制实现。
SELF_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd)
REAL="$SELF_DIR/../module/core/92_lynk_autokey_guard.sh"
if [ ! -r "$REAL" ]; then
  echo "ERROR: real guard missing: $REAL" >&2
  exit 1
fi
exec sh "$REAL" "$@"
