#!/usr/bin/env python3
import argparse
import copy
import os
import re
import struct
import sys
import tempfile
import zipfile
from pathlib import Path


def parse_class_bytes(data: bytes) -> dict:
    pos = 8
    (cp_count,) = struct.unpack_from(">H", data, pos)
    pos += 2
    cp = [None] * cp_count
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            (ln,) = struct.unpack_from(">H", data, pos)
            pos += 2
            cp[i] = ("utf8", data[pos : pos + ln].decode("utf-8", errors="replace"))
            pos += ln
        elif tag in (3, 4):
            cp[i] = ("num", struct.unpack_from(">I", data, pos)[0])
            pos += 4
        elif tag in (5, 6):
            cp[i] = ("num8", struct.unpack_from(">Q", data, pos)[0])
            pos += 8
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            cp[i] = ("ref1", struct.unpack_from(">H", data, pos)[0])
            pos += 2
        elif tag in (9, 10, 11, 12, 17, 18):
            cp[i] = ("ref2", struct.unpack_from(">HH", data, pos))
            pos += 4
        elif tag == 15:
            cp[i] = ("mh", struct.unpack_from(">BH", data, pos))
            pos += 3
        else:
            raise ValueError(f"Unknown constant-pool tag {tag} at slot {i}")
        i += 1

    def utf8(idx: int) -> str:
        return cp[idx][1] if idx and cp[idx] and cp[idx][0] == "utf8" else ""

    def cls_name(idx: int) -> str:
        return utf8(cp[idx][1]) if idx and cp[idx] else ""

    access, this_idx, super_idx, iface_cnt = struct.unpack_from(">HHHH", data, pos)
    pos += 8
    ifaces = [cls_name(struct.unpack_from(">H", data, pos + 2 * k)[0]) for k in range(iface_cnt)]
    pos += 2 * iface_cnt

    def parse_element_value(buf: bytes, p: int):
        tag = chr(buf[p])
        p += 1
        if tag in "BCDFIJSZs":
            (idx,) = struct.unpack_from(">H", buf, p)
            p += 2
            return (utf8(idx) if tag == "s" else cp[idx][1]), p
        if tag == "e":
            t_idx, c_idx = struct.unpack_from(">HH", buf, p)
            p += 4
            return (utf8(t_idx), utf8(c_idx)), p
        if tag == "c":
            (idx,) = struct.unpack_from(">H", buf, p)
            p += 2
            return utf8(idx), p
        if tag == "@":
            return parse_annotation(buf, p)
        if tag == "[":
            (n,) = struct.unpack_from(">H", buf, p)
            p += 2
            arr = []
            for _ in range(n):
                v, p = parse_element_value(buf, p)
                arr.append(v)
            return arr, p
        raise ValueError(f"Unknown annotation element_value tag {tag}")

    def parse_annotation(buf: bytes, p: int):
        t_idx, npairs = struct.unpack_from(">HH", buf, p)
        p += 4
        vals = {}
        for _ in range(npairs):
            (n_idx,) = struct.unpack_from(">H", buf, p)
            p += 2
            v, p = parse_element_value(buf, p)
            vals[utf8(n_idx)] = v
        return (utf8(t_idx), vals), p

    def parse_attrs(p: int):
        (acnt,) = struct.unpack_from(">H", data, p)
        p += 2
        anns = []
        for _ in range(acnt):
            an_idx, alen = struct.unpack_from(">HI", data, p)
            p += 6
            aname = utf8(an_idx)
            if aname in ("RuntimeVisibleAnnotations", "RuntimeInvisibleAnnotations"):
                q = p
                (nann,) = struct.unpack_from(">H", data, q)
                q += 2
                for _ in range(nann):
                    ann, q = parse_annotation(data, q)
                    anns.append(ann)
            p += alen
        return anns, p

    (fcnt,) = struct.unpack_from(">H", data, pos)
    pos += 2
    fields = {}
    for _ in range(fcnt):
        facc, fn_idx, fd_idx = struct.unpack_from(">HHH", data, pos)
        pos += 6
        fanns, pos = parse_attrs(pos)
        fields[(utf8(fn_idx), utf8(fd_idx))] = {"access": facc, "anns": fanns}

    (mcnt,) = struct.unpack_from(">H", data, pos)
    pos += 2
    methods = {}
    for _ in range(mcnt):
        macc, mn_idx, md_idx = struct.unpack_from(">HHH", data, pos)
        pos += 6
        manns, pos = parse_attrs(pos)
        methods[(utf8(mn_idx), utf8(md_idx))] = {"access": macc, "anns": manns}

    canns, pos = parse_attrs(pos)
    return {
        "this": cls_name(this_idx),
        "super": cls_name(super_idx),
        "ifaces": ifaces,
        "fields": fields,
        "methods": methods,
        "anns": canns,
    }


class JarIndex:
    def __init__(self, jar_path: Path):
        if not jar_path.is_file():
            raise FileNotFoundError(f"Required Minecraft target JAR not found: {jar_path}")
        self.zf = zipfile.ZipFile(jar_path, "r")
        self.names = set(self.zf.namelist())
        self.cache = {}

    def get_class(self, internal_name: str):
        if internal_name in self.cache:
            return self.cache[internal_name]
        entry = f"{internal_name}.class"
        if entry not in self.names:
            self.cache[internal_name] = None
            return None
        parsed = parse_class_bytes(self.zf.read(entry))
        self.cache[internal_name] = parsed
        return parsed

    def find_field_in_hierarchy(self, internal_name: str, fname: str, fdesc: str | None = None):
        cur = internal_name
        while cur and cur != "java/lang/Object":
            c = self.get_class(cur)
            if not c:
                break
            for n, d in c["fields"]:
                if n == fname and (fdesc is None or d == fdesc):
                    return (cur, n, d)
            cur = c["super"]
        return None

    def find_methods_in_hierarchy(self, internal_name: str, mname: str):
        found = []
        queue = [internal_name]
        seen = set()
        while queue:
            cur = queue.pop(0)
            if not cur or cur in seen:
                continue
            seen.add(cur)
            c = self.get_class(cur)
            if not c:
                continue
            for n, d in c["methods"]:
                if n == mname:
                    found.append((cur, n, d))
            if c["super"] and c["super"] != "java/lang/Object":
                queue.append(c["super"])
            queue.extend(c["ifaces"])
        return found


def desc_to_internal(desc: str) -> str:
    if desc.startswith("L") and desc.endswith(";"):
        return desc[1:-1]
    return desc.replace(".", "/")


def strip_ci_args(handler_desc: str) -> str | None:
    m = re.match(r"^\((.*)\)(.+)$", handler_desc)
    if not m:
        return None
    tokens = re.findall(r"\[*(?:[BCDFIJSZ]|L[^;]+;)", m.group(1))
    for idx, tok in enumerate(tokens):
        if tok in (
            "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;",
            "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;",
        ):
            return "(" + "".join(tokens[:idx]) + ")"
    return None


def decamel(s: str) -> str:
    return s[0].lower() + s[1:] if s else s


def audit_mixin_class(mc: dict, fabric: JarIndex, neoforge: JarIndex) -> tuple[int, int, list[str]]:
    issues = []
    checked_targets = 0
    checked_members = 0
    mixin_ann = next((vals for (at, vals) in mc["anns"] if at == "Lorg/spongepowered/asm/mixin/Mixin;"), None)
    if mixin_ann is None:
        return 0, 0, []
    targets = [desc_to_internal(cdesc) for cdesc in mixin_ann.get("value", [])]
    targets.extend(tstr.replace(".", "/") for tstr in mixin_ann.get("targets", []))

    for tgt in targets:
        checked_targets += 1
        fc = fabric.get_class(tgt)
        nc = neoforge.get_class(tgt)
        if fc is None:
            issues.append(f"[FABRIC MISSING TARGET CLASS] {mc['this']} -> {tgt}")
        if nc is None:
            issues.append(f"[NEOFORGE MISSING TARGET CLASS] {mc['this']} -> {tgt}")
        if fc is None or nc is None:
            continue

        for (fname, fdesc), finfo in mc["fields"].items():
            if any(at == "Lorg/spongepowered/asm/mixin/Shadow;" for (at, _) in finfo["anns"]):
                checked_members += 1
                if not fabric.find_field_in_hierarchy(tgt, fname, fdesc):
                    issues.append(f"[FABRIC MISSING @Shadow FIELD] {mc['this']}: {tgt}.{fname}:{fdesc}")
                if not neoforge.find_field_in_hierarchy(tgt, fname, fdesc):
                    issues.append(f"[NEOFORGE MISSING @Shadow FIELD] {mc['this']}: {tgt}.{fname}:{fdesc}")

        for (mname, mdesc), minfo in mc["methods"].items():
            for at, avals in minfo["anns"]:
                if at == "Lorg/spongepowered/asm/mixin/Shadow;":
                    checked_members += 1
                    if not any(d == mdesc for (_, _, d) in fabric.find_methods_in_hierarchy(tgt, mname)):
                        issues.append(f"[FABRIC MISSING @Shadow METHOD] {mc['this']}: {tgt}.{mname}{mdesc}")
                    if not any(d == mdesc for (_, _, d) in neoforge.find_methods_in_hierarchy(tgt, mname)):
                        issues.append(f"[NEOFORGE MISSING @Shadow METHOD] {mc['this']}: {tgt}.{mname}{mdesc}")

                elif at == "Lorg/spongepowered/asm/mixin/gen/Accessor;":
                    checked_members += 1
                    explicit = avals.get("value", "")
                    if explicit:
                        candidates = [explicit]
                    else:
                        candidates = []
                        for pfx in ("get", "is", "set"):
                            if mname.startswith(pfx) and len(mname) > len(pfx):
                                rest = mname[len(pfx) :]
                                candidates.extend([decamel(rest), rest])
                    mm = re.match(r"^\((.*)\)(.+)$", mdesc)
                    exp_fdesc = mm.group(2) if mm.group(1) == "" else mm.group(1)
                    if not any(fabric.find_field_in_hierarchy(tgt, cand, exp_fdesc) for cand in candidates):
                        issues.append(f"[FABRIC MISSING @Accessor FIELD] {mc['this']}.{mname}{mdesc} -> {tgt}")
                    if not any(neoforge.find_field_in_hierarchy(tgt, cand, exp_fdesc) for cand in candidates):
                        issues.append(f"[NEOFORGE MISSING @Accessor FIELD] {mc['this']}.{mname}{mdesc} -> {tgt}")

                elif at == "Lorg/spongepowered/asm/mixin/gen/Invoker;":
                    checked_members += 1
                    explicit = avals.get("value", "")
                    if explicit:
                        candidates = [explicit]
                    else:
                        candidates = []
                        for pfx in ("invoke", "call"):
                            if mname.startswith(pfx) and len(mname) > len(pfx):
                                rest = mname[len(pfx) :]
                                candidates.extend([decamel(rest), rest])
                                if rest == "New":
                                    candidates.append("<init>")
                    if not any(d == mdesc for cand in candidates for (_, _, d) in fabric.find_methods_in_hierarchy(tgt, cand)):
                        issues.append(f"[FABRIC MISSING @Invoker METHOD] {mc['this']}.{mname}{mdesc} -> {tgt}")
                    if not any(d == mdesc for cand in candidates for (_, _, d) in neoforge.find_methods_in_hierarchy(tgt, cand)):
                        issues.append(f"[NEOFORGE MISSING @Invoker METHOD] {mc['this']}.{mname}{mdesc} -> {tgt}")

                elif at in (
                    "Lorg/spongepowered/asm/mixin/injection/Inject;",
                    "Lorg/spongepowered/asm/mixin/injection/Redirect;",
                    "Lorg/spongepowered/asm/mixin/injection/ModifyArg;",
                    "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
                ):
                    checked_members += 1
                    method_specs = avals.get("method", [])
                    require_val = avals.get("require", -1)
                    arg_prefix = strip_ci_args(mdesc) if at.endswith("Inject;") else None
                    f_any_spec = False
                    n_any_spec = False
                    for spec in method_specs:
                        sm = re.match(r"^(?:L[^;]+;)?([^\(\*]+)(\*?)(?:\(([^\)]*)\)(.+))?$", spec)
                        if not sm:
                            continue
                        sname, _wc, sargs, sret = sm.group(1), sm.group(2), sm.group(3), sm.group(4)
                        f_cands = [d for (_, _, d) in fabric.find_methods_in_hierarchy(tgt, sname)]
                        n_cands = [d for (_, _, d) in neoforge.find_methods_in_hierarchy(tgt, sname)]
                        if sargs is not None:
                            full_d = f"({sargs}){sret}"
                            f_match = full_d in f_cands
                            n_match = full_d in n_cands
                        elif arg_prefix is not None and arg_prefix != "()":
                            f_match = any(d.startswith(arg_prefix) for d in f_cands)
                            n_match = any(d.startswith(arg_prefix) for d in n_cands)
                        else:
                            f_match = len(f_cands) > 0
                            n_match = len(n_cands) > 0
                        f_any_spec = f_any_spec or f_match
                        n_any_spec = n_any_spec or n_match

                    if not f_any_spec and require_val != 0:
                        issues.append(f"[FABRIC INJECTION MISMATCH] {mc['this']}.{mname}{mdesc} -> {tgt} ({method_specs})")
                    if not n_any_spec and require_val != 0:
                        issues.append(f"[NEOFORGE INJECTION MISMATCH] {mc['this']}.{mname}{mdesc} -> {tgt} ({method_specs})")
                    if not f_any_spec and not n_any_spec:
                        issues.append(f"[DEAD OPTIONAL INJECTION] {mc['this']}.{mname}{mdesc} -> {tgt} ({method_specs})")

                    at_list = []
                    if "at" in avals:
                        at_val = avals["at"]
                        if isinstance(at_val, list):
                            at_list.extend(at_val)
                        elif isinstance(at_val, tuple):
                            at_list.append(at_val)
                    for _, at_dict in at_list:
                        at_kind = at_dict.get("value", "")
                        at_tgt = at_dict.get("target", "")
                        if at_kind == "INVOKE" and at_tgt:
                            tm = re.match(r"^L([^;]+);([^\(]+)(\([^\)]*\).+)$", at_tgt)
                            if tm:
                                owner, imname, imdesc = tm.group(1), tm.group(2), tm.group(3)
                                checked_members += 1
                                f_inv = any(d == imdesc for (_, _, d) in fabric.find_methods_in_hierarchy(owner, imname))
                                n_inv = any(d == imdesc for (_, _, d) in neoforge.find_methods_in_hierarchy(owner, imname))
                                if not f_inv and require_val != 0:
                                    issues.append(f"[FABRIC @At INVOKE MISSING] {mc['this']}.{mname}: {at_tgt}")
                                if not n_inv and require_val != 0:
                                    issues.append(f"[NEOFORGE @At INVOKE MISSING] {mc['this']}.{mname}: {at_tgt}")
                        elif at_kind == "FIELD" and at_tgt:
                            tm = re.match(r"^L([^;]+);([^:]+):(.+)$", at_tgt)
                            if tm:
                                owner, ifname, ifdesc = tm.group(1), tm.group(2), tm.group(3)
                                checked_members += 1
                                if fabric.find_field_in_hierarchy(owner, ifname, ifdesc) is None and require_val != 0:
                                    issues.append(f"[FABRIC @At FIELD MISSING] {mc['this']}.{mname}: {at_tgt}")
                                if neoforge.find_field_in_hierarchy(owner, ifname, ifdesc) is None and require_val != 0:
                                    issues.append(f"[NEOFORGE @At FIELD MISSING] {mc['this']}.{mname}: {at_tgt}")

    return checked_targets, checked_members, issues


def run_self_test(sample_mc: dict, fabric: JarIndex, neoforge: JarIndex) -> None:
    bad_cls = copy.deepcopy(sample_mc)
    bad_cls["anns"] = [("Lorg/spongepowered/asm/mixin/Mixin;", {"value": ["Lnet/minecraft/NonExistentClass;"]})]
    _, _, iss = audit_mixin_class(bad_cls, fabric, neoforge)
    assert any("FABRIC MISSING TARGET CLASS" in x for x in iss) and any("NEOFORGE MISSING TARGET CLASS" in x for x in iss), iss

    bad_fld = copy.deepcopy(sample_mc)
    bad_fld["fields"][("anvilNonExistentField", "I")] = {
        "access": 2,
        "anns": [("Lorg/spongepowered/asm/mixin/Shadow;", {})],
    }
    _, _, iss = audit_mixin_class(bad_fld, fabric, neoforge)
    assert any("FABRIC MISSING @Shadow FIELD" in x for x in iss) and any("NEOFORGE MISSING @Shadow FIELD" in x for x in iss), iss

    bad_inj = copy.deepcopy(sample_mc)
    bad_inj["methods"][("anvilBadInject", "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V")] = {
        "access": 2,
        "anns": [
            (
                "Lorg/spongepowered/asm/mixin/injection/Inject;",
                {
                    "method": ["nonExistentTargetMethod()V"],
                    "at": [("Lorg/spongepowered/asm/mixin/injection/At;", {"value": "HEAD"})],
                },
            )
        ],
    }
    _, _, iss = audit_mixin_class(bad_inj, fabric, neoforge)
    assert any("FABRIC INJECTION MISMATCH" in x for x in iss) and any("NEOFORGE INJECTION MISMATCH" in x for x in iss), iss

    bad_inv = copy.deepcopy(sample_mc)
    first_tgt = desc_to_internal(sample_mc["anns"][0][1]["value"][0])
    first_m = next(iter(fabric.get_class(first_tgt)["methods"]))
    bad_inv["methods"][("anvilBadAtInvoke", "()V")] = {
        "access": 2,
        "anns": [
            (
                "Lorg/spongepowered/asm/mixin/injection/Inject;",
                {
                    "method": [f"{first_m[0]}{first_m[1]}"],
                    "at": [
                        (
                            "Lorg/spongepowered/asm/mixin/injection/At;",
                            {"value": "INVOKE", "target": f"L{first_tgt};missingInvokeTarget()V"},
                        )
                    ],
                },
            )
        ],
    }
    _, _, iss = audit_mixin_class(bad_inv, fabric, neoforge)
    assert any("FABRIC @At INVOKE MISSING" in x for x in iss) and any("NEOFORGE @At INVOKE MISSING" in x for x in iss), iss

    with tempfile.TemporaryDirectory() as tmp_dir:
        art = Path(tmp_dir) / "neoforge/build/moddev/artifacts"
        art.mkdir(parents=True)
        patched = art / "minecraft-patched-26.4.0.25-beta.jar"
        sources = art / "minecraft-patched-26.4.0.25-beta-sources.jar"
        patched.write_bytes(b"PK")
        sources.write_bytes(b"PK")
        resolved_clean = discover_default_neoforge_jar(Path(tmp_dir))
        assert resolved_clean == patched, f"expected {patched}, got {resolved_clean}"
        merged = art / "minecraft-patched-26.4.0.25-beta-merged.jar"
        merged.write_bytes(b"PK")
        resolved_warm = discover_default_neoforge_jar(Path(tmp_dir))
        assert resolved_warm == merged, f"expected {merged}, got {resolved_warm}"


def discover_default_fabric_jar() -> Path:
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle")))
    cand = gradle_home / "caches/fabric-loom/minecraftMaven/net/minecraft/minecraft-merged-deobf/26.4/minecraft-merged-deobf-26.4.jar"
    return cand


def discover_default_neoforge_jar(root: Path) -> Path:
    artifacts_dir = root / "neoforge/build/moddev/artifacts"
    if artifacts_dir.is_dir():
        merged = sorted(p for p in artifacts_dir.glob("minecraft-patched-*-merged.jar") if p.is_file())
        if merged:
            return merged[-1]
        patched = sorted(
            p
            for p in artifacts_dir.glob("minecraft-patched-*.jar")
            if p.is_file() and not p.name.endswith("-sources.jar") and not p.name.endswith("-merged.jar")
        )
        if patched:
            return patched[-1]
    return artifacts_dir / "minecraft-patched-26.4.0.25-beta.jar"


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--fabric-jar", type=Path, default=discover_default_fabric_jar())
    parser.add_argument(
        "--neoforge-jar",
        type=Path,
        default=discover_default_neoforge_jar(root),
    )
    parser.add_argument(
        "--mixin-classes-dir",
        type=Path,
        default=root / "common/build/classes/java/main/dev/itsuki/anvil/mixin",
    )
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if not args.mixin_classes_dir.is_dir():
        print(f"INCONCLUSIVE: compiled Mixin classes directory missing: {args.mixin_classes_dir}", file=sys.stderr)
        return 2
    mixin_files = sorted(args.mixin_classes_dir.rglob("*.class"))
    if not mixin_files:
        print(f"INCONCLUSIVE: zero compiled Mixin classes under {args.mixin_classes_dir}", file=sys.stderr)
        return 2
    if not args.fabric_jar.is_file():
        print(f"INCONCLUSIVE: Fabric target JAR missing: {args.fabric_jar}", file=sys.stderr)
        return 2
    if not args.neoforge_jar.is_file():
        print(f"INCONCLUSIVE: NeoForge target JAR missing: {args.neoforge_jar}", file=sys.stderr)
        return 2

    fabric = JarIndex(args.fabric_jar)
    neoforge = JarIndex(args.neoforge_jar)

    parsed_mixins = [parse_class_bytes(p.read_bytes()) for p in mixin_files]
    if args.self_test:
        sample = next(m for m in parsed_mixins if any(at == "Lorg/spongepowered/asm/mixin/Mixin;" and "value" in v for at, v in m["anns"]))
        run_self_test(sample, fabric, neoforge)
        print("  OK self-test controls verified (missing class, @Shadow field, @Inject target, @At INVOKE, and clean NeoForge JAR fallback verified)")

    total_targets = 0
    total_members = 0
    all_issues = []
    for mc in parsed_mixins:
        t_cnt, m_cnt, iss = audit_mixin_class(mc, fabric, neoforge)
        total_targets += t_cnt
        total_members += m_cnt
        all_issues.extend(iss)

    if all_issues:
        for iss in all_issues:
            print(f"  MISMATCH {iss}", file=sys.stderr)
        return 1

    print(
        f"  OK dual-loader Mixin bytecode audit verified: {len(parsed_mixins)} Mixin classes, "
        f"{total_targets} @Mixin targets, {total_members} bindings across Fabric 26.4 and NeoForge 26.4.0.25-beta"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
