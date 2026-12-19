#!/bin/bash
set -e

source "buildScript/init/env.sh"
ENV_NB4A=1
source "buildScript/lib/core/get_source_env.sh"
patch_file="$PWD/buildScript/lib/core/sniff.patch"
pushd ..

####

if [ ! -d "sing-box" ]; then
  git clone --depth=1 --branch v1.14.10 --no-checkout https://github.com/SagerNet/sing-box.git
fi
pushd sing-box
git checkout "$COMMIT_SING_BOX"
if ! git apply --reverse --check --quiet "$patch_file" 2>/dev/null; then
  git apply --check "$patch_file"
  git apply "$patch_file"
fi
popd

####

if [ ! -d "libneko" ]; then
  git clone --no-checkout https://github.com/MatsuriDayo/libneko.git
fi
pushd libneko
git checkout "$COMMIT_LIBNEKO"
popd

####

popd
