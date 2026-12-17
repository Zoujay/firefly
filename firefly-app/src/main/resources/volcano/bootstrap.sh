#!/bin/bash
# Firefly 部署 Bootstrap：由流水线服务渲染，随 RunCommand 下发，不要手工修改。
set -u
set -o pipefail
umask 022
exec 2>&1
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${PATH:-}"

fail() { echo "firefly: $2" >&2; exit "$1"; }
b64() { printf '%s' "$1" | base64 -d; }
# 只接受能直接当作一级目录名或文件名的值
plain() { case "$1" in '' | */* | . | ..) return 1 ;; esac; }
# 给下一步算出时间上限 limit：最后 10 秒留给收尾，赶在整条命令超时、被云助手强制终止之前结束
set_limit() {
  limit=$((TIMEOUT_SECONDS - SECONDS - 10))
  [ "$limit" -gt 0 ] || fail 206 "no time left: the command times out after ${TIMEOUT_SECONDS}s"
}

RELEASE_ID='@RELEASE_ID@'
HANDLING='@HANDLING@'
EXECUTABLE='@EXECUTABLE@'
EXPECTED_SIZE='@SIZE_BYTES@'
EXPECTED_SHA256='@SHA256@'
KEEP_RELEASES='@KEEP_RELEASES@'
TIMEOUT_SECONDS='@TIMEOUT_SECONDS@'

# 1. 检查工具
tools="base64 curl sha256sum flock wc readlink tail timeout"
case "$HANDLING" in
  TAR_GZ) tools="$tools tar gzip" ;;
  ZIP) tools="$tools unzip" ;;
esac
for tool in $tools; do
  command -v "$tool" > /dev/null 2>&1 || fail 202 "required tool not found: $tool"
done

APP_NAME="$(b64 '@APP_NAME_B64@')"
ROOT_DIR="$(b64 '@ROOT_DIR_B64@')"
TARGET_NAME="$(b64 '@TARGET_NAME_B64@')"
plain "$APP_NAME" && [ "${ROOT_DIR#/}" != "$ROOT_DIR" ] || fail 205 "invalid bootstrap parameters"
[ "$HANDLING" != FILE ] || plain "$TARGET_NAME" || fail 205 "invalid bootstrap parameters"

APP_DIR="$ROOT_DIR/$APP_NAME"
RELEASE_DIR="$APP_DIR/releases/$RELEASE_ID"
WORK_DIR="$APP_DIR/tmp/$RELEASE_ID"
LOG_FILE="$APP_DIR/logs/$RELEASE_ID.log"

# 2. 同一台机器上，同一个应用同时只允许一次部署
mkdir -p "$APP_DIR/releases" "$APP_DIR/logs" || fail 205 "cannot create $APP_DIR"
exec 9> "$APP_DIR/.lock" || fail 205 "cannot open lock file"
flock -n 9 || fail 201 "another deployment of $APP_NAME is running on this host"

# 3. 准备目录；拿到锁之后 tmp 里剩下的都是上次被强制终止留下的
[ ! -e "$RELEASE_DIR" ] || fail 205 "release already exists: $RELEASE_ID"
RELEASE_READY=0
cleanup() {
  rm -rf "$WORK_DIR"
  # 先删临时链接：第 7 步里没有执行完的 mv 不会再改动 current，接着看到的就是最终的指向。
  # 刚切换完就收到 SIGTERM 时 current 已经指向这次的发布目录，这时不能删它
  rm -f "$APP_DIR/.current.new"
  [ "$RELEASE_READY" = 1 ] || [ "$(readlink "$APP_DIR/current")" = "releases/$RELEASE_ID" ] \
    || rm -rf "$RELEASE_DIR" "$LOG_FILE"
}
trap cleanup EXIT
rm -rf "$APP_DIR/tmp"
mkdir -p "$WORK_DIR" "$RELEASE_DIR" && chmod 700 "$WORK_DIR" && : > "$LOG_FILE" \
  || fail 205 "cannot create release directory"
b64 '@DEPLOY_SCRIPT_B64@' > "$WORK_DIR/deploy.sh" || fail 205 "cannot write deploy script"

# 4. 下载：地址和请求头从标准输入交给 curl，不出现在进程参数和输出里。
#    curl 不把 3xx 当成失败，所以要核对状态码
DOWNLOAD="$WORK_DIR/artifact"
set_limit
http_code="$(b64 '@CURL_CONFIG_B64@' | curl --config - --fail --silent --show-error \
  --connect-timeout 10 --max-time "$limit" \
  --retry 2 --retry-delay 2 --retry-max-time "$limit" \
  --output "$DOWNLOAD" --write-out '%{http_code}')" && [ "$http_code" = 200 ] \
  || fail 203 "download failed (http ${http_code:-000})"

# 5. 校验大小和 SHA-256
actual_size="$(wc -c < "$DOWNLOAD")" || fail 204 "cannot read the downloaded file"
actual_size="${actual_size//[[:space:]]/}"
[ "$actual_size" = "$EXPECTED_SIZE" ] \
  || fail 204 "size mismatch: expected $EXPECTED_SIZE, got $actual_size"
actual_sha256="$(sha256sum "$DOWNLOAD")" || fail 204 "cannot compute sha256"
actual_sha256="${actual_sha256%% *}"
[ "$actual_sha256" = "$EXPECTED_SHA256" ] || fail 204 "sha256 mismatch: got $actual_sha256"

# 6. 放入发布目录
case "$HANDLING" in
  TAR_GZ)
    # 以 root 解压时也套用 umask、去掉 setuid；压缩包里的 ./ 不改变发布目录自己的权限
    tar -xzf "$DOWNLOAD" -C "$RELEASE_DIR" --no-same-owner --no-same-permissions \
      --no-overwrite-dir || fail 205 "cannot unpack tar.gz"
    ;;
  ZIP)
    # -o：有同名的条目时以后面的为准，不停下来询问
    unzip -q -o "$DOWNLOAD" -d "$RELEASE_DIR" || fail 205 "cannot unpack zip"
    ;;
  FILE)
    mv "$DOWNLOAD" "$RELEASE_DIR/$TARGET_NAME" || fail 205 "cannot place the artifact"
    if [ "$EXECUTABLE" = 1 ]; then mode=755; else mode=644; fi
    chmod "$mode" "$RELEASE_DIR/$TARGET_NAME" || fail 205 "cannot set the file mode"
    ;;
  *)
    fail 205 "unknown handling: $HANDLING"
    ;;
esac

# 7. 把 current 指向新的发布目录（rename 是原子的）
switch_current() {
  ln -sfn "$1" "$APP_DIR/.current.new" && mv -Tf "$APP_DIR/.current.new" "$APP_DIR/current"
}
set_limit
PREVIOUS="$(readlink "$APP_DIR/current" 2> /dev/null || true)"
switch_current "releases/$RELEASE_ID" || fail 205 "cannot switch current"
RELEASE_READY=1

# 8. 执行部署脚本：工作目录是发布目录
export FIREFLY_APP_NAME="$APP_NAME"
export FIREFLY_APP_DIR="$APP_DIR"
export FIREFLY_RELEASE_DIR="$RELEASE_DIR"
export FIREFLY_ARTIFACT_FILE=""
[ "$HANDLING" = FILE ] && FIREFLY_ARTIFACT_FILE="$RELEASE_DIR/$TARGET_NAME"
export FIREFLY_ARTIFACT_NAME="$(b64 '@ARTIFACT_NAME_B64@')"
export FIREFLY_ARTIFACT_VERSION="$(b64 '@ARTIFACT_VERSION_B64@')"
export FIREFLY_ARTIFACT_SHA256="$EXPECTED_SHA256"
export FIREFLY_PIPELINE_BUILD_ID='@PIPELINE_BUILD_ID@'

# timeout 让脚本在自己的进程组里执行，到了时间上限连同它的子进程一起终止。脚本自己不继承锁的
# 文件描述符，拿着锁的是等它结束的 timeout：Bootstrap 被强制终止时，锁要到脚本结束才放开
started=$SECONDS
{
  timeout -k 5 "$limit" /bin/bash -c 'exec 9>&-; cd "$1" && exec /bin/bash "$2"' \
    firefly "$RELEASE_DIR" "$WORK_DIR/deploy.sh"
} > "$LOG_FILE" 2>&1 < /dev/null
rc=$?
timed_out=0
case "$rc" in 124 | 137) [ $((SECONDS - started)) -lt "$limit" ] || timed_out=1 ;; esac

# 9. 部署脚本失败：把 current 指回原来的位置，不重新执行脚本。做完这件事再输出：读输出的
#    一方已经不在时，Bootstrap 一输出就会被 SIGPIPE 终止
if [ "$rc" -ne 0 ]; then
  if [ -n "$PREVIOUS" ]; then
    switch_current "$PREVIOUS" || echo "firefly: cannot restore current to $PREVIOUS" >&2
  else
    rm -f "$APP_DIR/current"
  fi
fi
tail -c 8192 "$LOG_FILE"
[ "$timed_out" = 0 ] || fail 206 "deploy script was stopped after $limit seconds"
if [ "$rc" -ne 0 ]; then
  echo "firefly: deploy script exited with $rc" >&2
  if [ "$rc" -ge 200 ] && [ "$rc" -le 210 ]; then exit 210; fi
  exit "$rc"
fi

# 10. 清理旧的发布目录：保留最近 KEEP_RELEASES 个，失败不影响结果
active="$(readlink "$APP_DIR/current" 2> /dev/null || true)"
ls -1 "$APP_DIR/releases" | LC_ALL=C sort | head -n "-$KEEP_RELEASES" | while IFS= read -r old; do
  [ "releases/$old" = "$active" ] && continue
  rm -rf "$APP_DIR/releases/$old" "$APP_DIR/logs/$old.log"
done
echo "firefly: deployed $RELEASE_ID"
exit 0
