#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <version>  (e.g. $0 2.0.1)"
  exit 1
fi

VERSION="${1#v}"
TAG="v${VERSION}"
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_DIR"

if [[ -n "$(git status --porcelain)" ]]; then
  echo "Working tree has uncommitted changes. Commit or stash first."
  exit 1
fi

CUR_CODE=$(grep '^VERSION_CODE=' version.properties | cut -d= -f2)
NEXT_CODE=$((CUR_CODE + 1))

cat > version.properties <<EOF
VERSION_NAME=${VERSION}
VERSION_CODE=${NEXT_CODE}
EOF

DATE_STR=$(date +%Y-%m-%d)
python3 - <<PY
from pathlib import Path
import re

ver = "${VERSION}"
init_p = Path("core/airbridge_core/__init__.py")
init_p.write_text(re.sub(r'__version__\s*=\s*"[^"]+"', f'__version__ = "{ver}"', init_p.read_text()), encoding="utf-8")

toml_p = Path("core/pyproject.toml")
toml_p.write_text(re.sub(r'version\s*=\s*"[^"]+"', f'version = "{ver}"', toml_p.read_text(), count=1), encoding="utf-8")

cl_p = Path("CHANGELOG.md")
txt = cl_p.read_text(encoding="utf-8")
header = "## [${VERSION}] - ${DATE_STR}\n\n### Changed\n- Release ${TAG}\n\n"
if "## [${VERSION}]" not in txt:
    idx = txt.find("## [")
    cl_p.write_text((txt[:idx] + header + txt[idx:]) if idx >= 0 else (txt + "\n" + header), encoding="utf-8")
PY

"${REPO_DIR}/scripts/build-all.sh"

git add version.properties core/airbridge_core/__init__.py core/pyproject.toml CHANGELOG.md
git commit -m "chore(release): ${TAG} (build ${NEXT_CODE})"
git tag -a "$TAG" -m "Release ${TAG}"
git push origin main --follow-tags

echo "Released ${TAG} (versionCode=${NEXT_CODE}). GitHub Actions will publish macOS + Android + Core assets."
