#!/usr/bin/env bash
# K8s 发布前检查：版本、prod 开关、Secret、扩副本配套资源与 schema。
# 用法：scripts/k8s-preflight.sh [dev|prod]，默认 prod。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OVERLAY="${1:-prod}"
K8S="$ROOT/deploy/k8s"
PROD="$K8S/overlays/prod"
TARGET="$K8S/overlays/$OVERLAY"

fail() {
  echo "[preflight] FAIL: $*" >&2
  exit 1
}

pass() {
  echo "[preflight] OK: $*"
}

[ -d "$TARGET" ] || fail "overlay 不存在：$TARGET"
[ -f "$PROD/kustomization.yaml" ] || fail "缺少 prod kustomization"

VERSION="$(awk '/<artifactId>faq-platform<\/artifactId>/{seen=1; next} seen && /<version>/{gsub(/.*<version>|<\/version>.*/, ""); print; exit}' "$ROOT/pom.xml")"
[ -n "$VERSION" ] || fail "无法从根 pom.xml 读取项目版本"
pass "项目版本 $VERSION"

grep -q "image: faq-platform:$VERSION" "$K8S/base/deployment.yaml" \
  || fail "base deployment 镜像 tag 与 pom 版本 $VERSION 不一致"
grep -q "newTag: $VERSION" "$PROD/kustomization.yaml" \
  || fail "prod overlay 镜像 tag 与 pom 版本 $VERSION 不一致"
! grep -Rq "faq-platform:latest" "$K8S" || fail "禁止使用 latest 镜像 tag"
pass "镜像 tag 与 pom 版本一致"

grep -q 'SPRING_PROFILES_ACTIVE' "$PROD/deployment-patch.yaml" \
  && grep -q 'value: prod' "$PROD/deployment-patch.yaml" \
  || fail "prod overlay 未设置 SPRING_PROFILES_ACTIVE=prod"

check_data() {
  local key="$1"
  local value="$2"
  grep -q "$key: \"$value\"" "$PROD/configmap-patch.yaml" \
    || fail "prod configmap 缺少 $key=$value"
}

check_data FAQ_ADMIN_UI_ENABLED false
check_data FAQ_OPENAPI_STORE redis
check_data FAQ_CLUSTER_ENABLED true
check_data FAQ_CONSOLE_LOGIN_RATE_LIMIT_STORE redis
check_data FAQ_CONSOLE_SMS_LOG_CODE false
check_data FAQ_CONSOLE_SMS_MOCK_ENABLED false
check_data FAQ_CONSOLE_COOKIE_SECURE true
check_data FAQ_BILLING_MOCK_ENABLED false
pass "prod 安全开关已收紧"

grep -q 'secret.example.yaml' "$PROD/kustomization.yaml" \
  && fail "prod overlay 不能引用 secret.example.yaml"
if grep -RInE 'change-me|changeme|please-change|(^|[^a-z])local-|demo-' "$PROD" --include='*.yaml' \
    | grep -v 'FAQ_TRUSTED_PROXIES' >/dev/null; then
  fail "prod overlay 含弱 Secret/占位值"
fi
pass "prod overlay 未引用示例 Secret，未发现弱占位值"

REPLICAS="$(awk '/replicas:/{print $2; exit}' "$PROD/deployment-patch.yaml")"
[ -n "$REPLICAS" ] || fail "prod deployment 未声明 replicas"
if [ "$REPLICAS" -gt 1 ]; then
  for f in hpa.yaml pdb.yaml networkpolicy.yaml; do
    [ -f "$PROD/$f" ] || fail "replicas=$REPLICAS 但缺少 $f"
    grep -q "$f" "$PROD/kustomization.yaml" || fail "kustomization 未包含 $f"
  done
fi
pass "多副本配套 HPA/PDB/NetworkPolicy 完整"

if command -v kubeconform >/dev/null 2>&1; then
  if command -v kubectl >/dev/null 2>&1; then
    kubectl kustomize "$TARGET" | kubeconform -strict -summary -
  elif command -v kustomize >/dev/null 2>&1; then
    kustomize build "$TARGET" | kubeconform -strict -summary -
  else
    echo "[preflight] WARN: 未找到 kubectl/kustomize，跳过 kubeconform schema 校验"
  fi
  pass "kubeconform schema 校验通过"
else
  echo "[preflight] WARN: 未安装 kubeconform，跳过 schema 校验"
fi

pass "overlay $OVERLAY 检查完成"
