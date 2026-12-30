#!/usr/bin/env bash
# Fetch pinned chibi-tts / chibi-yomi int8 models + words.tsv (Apache-2.0)
# and sizumita/lexibit-yomi dictionary/model (CC BY-SA 4.0)
# into models/ (gitignored) with SHA-256 verification.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
DST="$ROOT_DIR/models"
mkdir -p "$DST/lexibit"
cd "$DST"

dl() { # name url expected_sha256
  local name="$1" url="$2" sha="$3"
  if [ -s "$name" ]; then
    local cur
    cur="$(sha256sum "$name" | awk '{print $1}')"
    if [ "$cur" = "$sha" ]; then
      echo "have $name (sha256 ok)"
      return
    fi
    echo "sha256 mismatch for existing $name, re-downloading..."
  fi
  echo "fetch $name"
  curl -fL -o "$name.tmp" "$url"
  local got
  got="$(sha256sum "$name.tmp" | awk '{print $1}')"
  if [ "$got" != "$sha" ]; then
    rm -f "$name.tmp"
    echo "sha256 mismatch for $name: got $got want $sha" >&2
    exit 1
  fi
  mv "$name.tmp" "$name"
}

dl chibi-tts-int8.gguf \
  https://huggingface.co/simulacra-inc/chibi-tts/resolve/dbf18c4be44f3f77beb3187d861aacb60336462f/chibi-runtime/chibi-tts-int8.gguf \
  38b778d93e4defa6567f4ecf976be129b7e39ae456b16996d4a2fe670a248b66

dl chibi-yomi-int8.gguf \
  https://huggingface.co/simulacra-inc/chibi-yomi/resolve/d76d99c3c193db5bdd3086cb1723e80fb70749fd/chibi-runtime/chibi-yomi-int8.gguf \
  340682bf27f951d72f36e963c93589c1267a05eaee698f82f9c539dc345feebc

dl words.tsv \
  https://huggingface.co/simulacra-inc/chibi-yomi/resolve/d76d99c3c193db5bdd3086cb1723e80fb70749fd/words.tsv \
  81fe65501b38d1428b8b23b721163d4cd80a2add9789f30fa1b66f799c0e5c3e

# sizumita/lexibit-yomi (dictionary/model: CC BY-SA 4.0)
dl lexibit/dictionary.lyx \
  https://huggingface.co/sizumita/lexibit-yomi/resolve/914dcb443df73823dca5252a6bb9c82f0a2f37f8/dictionary.lyx \
  968e86e304f2edef87adc0f652966123e8b8c186a2e820d03a4a62e1d84c3227

dl lexibit/lexibit-yomi-fast.lbq \
  https://huggingface.co/sizumita/lexibit-yomi/resolve/914dcb443df73823dca5252a6bb9c82f0a2f37f8/lexibit-runtime/lexibit-yomi-fast.lbq \
  6f755dcf7c20ee4a674632017768622367197e97b6ed7b059c2098da49531fd7

dl lexibit/NOTICE.txt \
  https://huggingface.co/sizumita/lexibit-yomi/resolve/914dcb443df73823dca5252a6bb9c82f0a2f37f8/NOTICE.txt \
  cffa0f6c87a338cf903853da8af78060aeaaedf610904e4e3d1a44695a29f2b5

echo "models ready: $(du -sh "$DST" | cut -f1) in $DST"
