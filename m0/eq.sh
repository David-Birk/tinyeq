#!/usr/bin/env bash
# TinyEQ M0: Bänder der filter-chain live per pw-cli ändern.
#   eq.sh band <1-10> <gain_dB> [freq_Hz] [q]
#   eq.sh preamp <gain_dB>
#   eq.sh reset
#   eq.sh show
# Benötigt: pw-cli, pw-dump, jq
set -euo pipefail

NODE_NAME="effect_input.tinyeq"

node_id() {
  pw-dump | jq -r --arg n "$NODE_NAME" \
    '.[] | select(.type == "PipeWire:Interface:Node" and .info.props["node.name"] == $n) | .id' \
    | head -n1
}

ID="$(node_id)"
if [[ -z "$ID" ]]; then
  echo "Node $NODE_NAME nicht gefunden. Ist tinyeq-m0.conf geladen?" >&2
  exit 1
fi

set_params() {
  pw-cli set-param "$ID" Props "{ params = [ $* ] }" >/dev/null
}

case "${1:-}" in
  band)
    b="$2"; g="$3"
    p="\"eq_band_$b:Gain\" $g"
    [[ -n "${4:-}" ]] && p="$p \"eq_band_$b:Freq\" $4"
    [[ -n "${5:-}" ]] && p="$p \"eq_band_$b:Q\" $5"
    set_params "$p"
    ;;
  preamp)
    set_params "\"preamp:Gain\" $2"
    ;;
  reset)
    p="\"preamp:Gain\" 0.0"
    for b in $(seq 1 10); do p="$p \"eq_band_$b:Gain\" 0.0"; done
    set_params "$p"
    ;;
  show)
    pw-dump "$ID" | jq '.[0].info.params.Props[] | select(.params) | .params'
    ;;
  *)
    sed -n '2,7p' "$0"
    exit 1
    ;;
esac
