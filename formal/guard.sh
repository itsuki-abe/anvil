#!/usr/bin/env bash
# Read git objects only when comparing base..head. Never source, build, or check out the candidate tree.
set -euo pipefail

run_self_test() {
  local guard_script
  guard_script="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
  local tmp
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' RETURN
  (
    set -euo pipefail
    cd "$tmp"
    git init -q
    git config user.name "Anvil Formal Guard Test"
    git config user.email "formal@anvil.invalid"
    mkdir -p formal/lean formal/tla scripts .github/workflows

    cat > formal/tla/Example.cfg << 'CFG'
SPECIFICATION Spec
INVARIANTS
  TypeOK
  NoFreedSliceRendered
PROPERTY
  LivenessProp
CFG
    echo 'TypeOK == TRUE' > formal/tla/Example.tla
    cat > formal/lean/Example.lean << 'LEAN'
theorem bucket_sound : 1 = 1 := rfl
lemma helper_bound : 2 = 2 := rfl
LEAN
    cat > scripts/verify-formal.sh << 'VERIFY'
#!/usr/bin/env bash
set -euo pipefail
lean -DwarningAsError=true --run formal/lean/Example.lean
java -cp "$TLA_JAR" tlc2.TLC -deadlock -config formal/tla/Example.cfg formal/tla/Example.tla
mutate free_alloc_no_epoch_bump formal/tla/Example.tla
./gradlew :common:test --tests dev.itsuki.anvil.FormalSpecsParityTest
VERIFY
    cat > .github/workflows/ci.yml << 'YAML'
name: ci
on: [pull_request]
jobs:
  formal:
    runs-on: ubuntu-latest
    steps:
      - name: Verify formal specs
        run: ./scripts/verify-formal.sh
YAML
    git add .
    git commit -qm baseline
    base="$(git rev-parse HEAD)"

    expect_guard() {
      local expected_rc=$1
      local expected_substr=${2:-}
      git add -A
      git commit -qm candidate
      local rc=0
      local out=""
      out="$(bash "$guard_script" "$base" HEAD 2>&1)" || rc=$?
      if [[ "$rc" != "$expected_rc" || "$out" != *"$expected_substr"* ]]; then
        printf 'guard self-test failed: expected rc=%s (%s), got rc=%s (%s)\n' \
          "$expected_rc" "$expected_substr" "$rc" "$out" >&2
        exit 1
      fi
      git reset --hard -q "$base"
    }

    echo 'theorem added_fact : 3 = 3 := rfl' >> formal/lean/Example.lean
    sed -i '/NoFreedSliceRendered/a\  ExtraInv' formal/tla/Example.cfg
    expect_guard 0

    sed -i '/NoFreedSliceRendered/d' formal/tla/Example.cfg
    expect_guard 1 'invariant NoFreedSliceRendered'

    printf 'SPECIFICATION Spec\nINVARIANTS\n  TypeOK\n(*\n  NoFreedSliceRendered\n*)\nPROPERTY\n  LivenessProp\n' > formal/tla/Example.cfg
    expect_guard 1 'invariant NoFreedSliceRendered'

    printf 'SPECIFICATION Spec\nINVARIANTS\n  TypeOK\n  \\* NoFreedSliceRendered\nPROPERTY\n  LivenessProp\n' > formal/tla/Example.cfg
    expect_guard 1 'invariant NoFreedSliceRendered'

    sed -i '/LivenessProp/d' formal/tla/Example.cfg
    expect_guard 1 'property LivenessProp'

    printf '/- /- nested -/\ntheorem bucket_sound : 1 = 1 := rfl\n-/\nlemma helper_bound : 2 = 2 := rfl\n' > formal/lean/Example.lean
    expect_guard 1 'theorem bucket_sound'

    printf '/-- doc comment -/\ntheorem bucket_sound : 1 = 1 := rfl\nlemma helper_bound : 2 = 2 := rfl\n' > formal/lean/Example.lean
    expect_guard 0

    rm formal/lean/Example.lean
    expect_guard 1 'theorem bucket_sound'

    sed -i '2a exit 0' scripts/verify-formal.sh
    expect_guard 1 'script active'

    sed -i '/tlc2.TLC/d' scripts/verify-formal.sh
    expect_guard 1 'invoke tlc2.TLC'

    sed -i '/mutate free_alloc_no_epoch_bump/d' scripts/verify-formal.sh
    expect_guard 1 'mutation free_alloc_no_epoch_bump'

    sed -i '/FormalSpecsParityTest/d' scripts/verify-formal.sh
    expect_guard 1 'gradle_test dev.itsuki.anvil.FormalSpecsParityTest'

    sed -i 's|run: ./scripts/verify-formal.sh|run: ./scripts/verify-formal.sh \|\| true|' .github/workflows/ci.yml
    expect_guard 1 'check scripts/verify-formal.sh'
  )
}

if [[ "${1:-}" == "--self-test" ]]; then
  run_self_test
  exit 0
fi

base=${1:?base commit required}
head=${2:?candidate commit required}
git rev-parse --verify "$base^{commit}" >/dev/null
git rev-parse --verify "$head^{commit}" >/dev/null

modified=$(git diff --no-renames --diff-filter=MDT --name-only "$base" "$head" -- \
  'formal/*.lean' 'formal/lean/*.lean' 'formal/*.cfg' 'formal/tla/*.cfg' 'formal/*.sh' \
  'scripts/verify-formal.sh' 'scripts/verify-all.sh' '.github/workflows/*.yml')
[[ -n "$modified" ]] || exit 0

obligations() {
  case "$2" in
    *.lean|*.cfg)
      git show "$1:$2" | awk -v file="$2" '
        BEGIN {
          lean = (file ~ /\.lean$/)
          open = lean ? "/-" : "(*"; closeToken = lean ? "-/" : "*)"
          comment = lean ? "--" : "\\*"
        }
        {
          out = ""
          for (i=1; i<=length($0); i++) {
            two = substr($0,i,2)
            if (!depth && two == comment) break
            if (two == open) { depth++; out = out " "; i++ }
            else if (depth && two == closeToken) { depth--; i++ }
            else if (!depth) out = out substr($0,i,1)
          }
          $0 = out
        }
        lean && /^[[:space:]]*(theorem|lemma)[[:space:]]/ {sub(/:$/, "", $2); print $1, $2}
        lean {next}
        /^[[:space:]]*(INVARIANTS?|PROPERT(Y|IES))[[:space:]]*($|[[:space:]])/ {
          kind = ($1 ~ /^INV/ ? "invariant" : "property")
          for (i=2; i<=NF; i++) print kind, $i
          next
        }
        /^[[:space:]]*(CHECK_DEADLOCK|CONSTANTS?|SPECIFICATION|INIT|NEXT|CONSTRAINTS?|ACTION_CONSTRAINTS?|SYMMETRY|VIEW|ALIAS|POSTCONDITION)($|[[:space:]])/ { kind = "" }
        kind && NF > 0 {
          ok = 1
          for (i=1; i<=NF; i++) if ($i !~ /^[a-zA-Z_][a-zA-Z_0-9]*$/) ok = 0
          if (ok) for (i=1; i<=NF; i++) print kind, $i
        }
      ' | LC_ALL=C sort -u
      ;;
    *.sh)
      git show "$1:$2" | awk '
        /^[[:space:]]*(#|$)/ {next}
        /^[[:space:]]*(set|export|cd|echo|printf|true|:)([[:space:]]|$)/ {next}
        /^exit([[:space:]]+0)?([;[:space:]]|$)/ {disabled=1}
        !active && $1 == "exit" {disabled=1}
        $1 == "mutate" {print "mutation", $2}
        $1 == "run_tlc" {print "run_tlc", $2}
        $1 == "run_lean" {print "run_lean", $2}
        /(^|[[:space:]])tlc2\.TLC([[:space:]]|$)/ {print "invoke tlc2.TLC"}
        /--run[[:space:]]+formal\/lean\/[A-Za-z0-9_.-]+\.lean/ {
          for (i=1; i<=NF; i++) {
            if ($i ~ /^formal\/lean\/[A-Za-z0-9_.-]+\.lean$/) print "lean_spec", $i
          }
        }
        /--tests[[:space:]]+[A-Za-z0-9_.$]+/ {
          for (i=1; i<NF; i++) {
            if ($i == "--tests") print "gradle_test", $(i+1)
          }
        }
        {active=1}
        END {if (active && !disabled) print "script active"}
      ' | LC_ALL=C sort -u
      ;;
    *.yml)
      git show "$1:$2" | awk '
        function flush_step(   i) {
          for (i=1; i<=n; i++) job_checks[++jn] = checks[i] " " condition
          n=0; condition=""; in_run=0; run_exited=0
        }
        function flush_job(   i) {
          flush_step()
          for (i=1; i<=jn; i++) print job_checks[i], job_cond
          jn=0; job_cond=""
        }
        function record(line,   i, nf, f) {
          if (run_exited) return
          if (line ~ /(^|[;&|{]|(^|[[:space:]])(then|do|else))[[:space:]]*exit([[:space:]]+0)?([[:space:]]*([;&|}#]|$))/) {
            run_exited = 1
            return
          }
          if (line ~ /\|\|[[:space:]]*(true|:)([[:space:]]*([;&|#]|$))/) return
          if (line ~ /formal\/|scripts\/verify-formal\.sh/) {
            gsub(/[\047";]/, " ", line)
            nf = split(line, f, /[[:space:]]+/)
            for (i=1; i<=nf; i++) {
              if (f[i] ~ /^(\.\/)?(formal\/.*\.sh|scripts\/verify-formal\.sh)$/) {
                sub(/^\.\//, "", f[i])
                checks[++n]="check " f[i]
              }
            }
          }
        }
        /^[[:space:]]*#/ { next }
        {
          if (in_run && $0 !~ /^[[:space:]]*$/ && $0 !~ /^         /) {
            in_run = 0; run_exited = 0
          }
        }
        in_run {
          if ($0 ~ /^[[:space:]]*$/) next
          sub(/[[:space:]]+#.*$/, "")
          while ($0 ~ /\\[[:space:]]*$/) {
            sub(/\\[[:space:]]*$/, "")
            if ((getline more) > 0) {
              sub(/[[:space:]]+#.*$/, "", more)
              $0 = $0 " " more
            } else break
          }
          record($0)
          next
        }
        /^jobs:[[:space:]]*(#.*)?$/ { flush_job(); in_jobs=1; next }
        /^[^[:space:]#]/ { flush_job(); in_jobs=0; next }
        in_jobs && /^  [a-zA-Z0-9_.-]+:[[:space:]]*(#.*)?$/ { flush_job(); next }
        in_jobs && /^    (if|continue-on-error)[[:space:]]*:/ {
          sub(/[[:space:]]+#.*$/, "")
          job_cond = job_cond $0
          next
        }
        /^      - / { flush_step(); sub(/^      - /, "        ") }
        /^        (if|continue-on-error)[[:space:]]*:/ {
          sub(/[[:space:]]+#.*$/, "")
          condition = condition $0
          next
        }
        /^        run[[:space:]]*:/ {
          run_exited = 0
          sub(/[[:space:]]+#.*$/, "")
          if ($0 ~ /^        run[[:space:]]*:[[:space:]]*[|>][-+]?[[:space:]]*$/) {
            in_run = 1
          } else {
            cmd = $0
            sub(/^        run[[:space:]]*:[[:space:]]*/, "", cmd)
            record(cmd)
          }
          next
        }
        END { flush_job() }
      ' | LC_ALL=C sort -u
      ;;
  esac
}

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
while IFS= read -r path; do
  case "$path" in
    *.cfg|*.lean|*.yml|*.sh)
      obligations "$base" "$path" > "$tmp/base"
      : > "$tmp/head"
      if git cat-file -e "$head:$path" 2>/dev/null; then
        obligations "$head" "$path" > "$tmp/head"
      fi
      LC_ALL=C comm -23 "$tmp/base" "$tmp/head" > "$tmp/removed"
      if [[ -s "$tmp/removed" ]]; then
        echo "::error::Formal obligations removed from $path"
        cat "$tmp/removed"
        exit 1
      fi
      ;;
  esac
done <<< "$modified"
