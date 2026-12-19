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

INVOKE_OPCODES = {0xB6, 0xB7, 0xB8, 0xB9}
FIELD_OPCODES = {0xB2, 0xB3, 0xB4, 0xB5}

FIXED_OP_LENGTHS = {
    0x10: 2,
    0x11: 3,
    0x12: 2,
    0x13: 3,
    0x14: 3,
    0x15: 2,
    0x16: 2,
    0x17: 2,
    0x18: 2,
    0x19: 2,
    0x36: 2,
    0x37: 2,
    0x38: 2,
    0x39: 2,
    0x3A: 2,
    0x84: 3,
    0x99: 3,
    0x9A: 3,
    0x9B: 3,
    0x9C: 3,
    0x9D: 3,
    0x9E: 3,
    0x9F: 3,
    0xA0: 3,
    0xA1: 3,
    0xA2: 3,
    0xA3: 3,
    0xA4: 3,
    0xA5: 3,
    0xA6: 3,
    0xA7: 3,
    0xA8: 3,
    0xA9: 2,
    0xB2: 3,
    0xB3: 3,
    0xB4: 3,
    0xB5: 3,
    0xB6: 3,
    0xB7: 3,
    0xB8: 3,
    0xB9: 5,
    0xBA: 5,
    0xBB: 3,
    0xBC: 2,
    0xBD: 3,
    0xC0: 3,
    0xC1: 3,
    0xC5: 4,
    0xC6: 3,
    0xC7: 3,
    0xC8: 5,
    0xC9: 5,
}


def extract_code_refs(code: bytes, cp: list) -> tuple[set[tuple[str, str, str]], set[tuple[str, str, str]]]:
    invokes: set[tuple[str, str, str]] = set()
    fields: set[tuple[str, str, str]] = set()

    def utf8(idx: int) -> str:
        return cp[idx][1] if 0 < idx < len(cp) and cp[idx] and cp[idx][0] == "utf8" else ""

    def resolve_member(cp_idx: int) -> tuple[str, str, str] | None:
        if not (0 < cp_idx < len(cp)) or not cp[cp_idx] or cp[cp_idx][0] != "ref2":
            return None
        cls_idx, nt_idx = cp[cp_idx][1]
        if not (0 < cls_idx < len(cp)) or not cp[cls_idx] or cp[cls_idx][0] != "ref1":
            return None
        if not (0 < nt_idx < len(cp)) or not cp[nt_idx] or cp[nt_idx][0] != "ref2":
            return None
        owner = utf8(cp[cls_idx][1])
        name_idx, desc_idx = cp[nt_idx][1]
        return (owner, utf8(name_idx), utf8(desc_idx))

    pc = 0
    n = len(code)
    while pc < n:
        op = code[pc]
        if op in INVOKE_OPCODES:
            ref = resolve_member(struct.unpack_from(">H", code, pc + 1)[0])
            if ref is not None:
                invokes.add(ref)
            pc += 5 if op == 0xB9 else 3
        elif op in FIELD_OPCODES:
            ref = resolve_member(struct.unpack_from(">H", code, pc + 1)[0])
            if ref is not None:
                fields.add(ref)
            pc += 3
        elif op == 0xAA:
            pad = (4 - ((pc + 1) % 4)) % 4
            p = pc + 1 + pad
            _default, low, high = struct.unpack_from(">iii", code, p)
            pc = p + 12 + 4 * (high - low + 1)
        elif op == 0xAB:
            pad = (4 - ((pc + 1) % 4)) % 4
            p = pc + 1 + pad
            _default, npairs = struct.unpack_from(">ii", code, p)
            pc = p + 8 + 8 * npairs
        elif op == 0xC4:
            sub_op = code[pc + 1]
            pc += 6 if sub_op == 0x84 else 4
        else:
            pc += FIXED_OP_LENGTHS.get(op, 1)

    return invokes, fields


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

    def parse_attrs(p: int, collect_code: bool = False):
        (acnt,) = struct.unpack_from(">H", data, p)
        p += 2
        anns = []
        invokes: set[tuple[str, str, str]] = set()
        fields: set[tuple[str, str, str]] = set()
        has_code = False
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
            elif collect_code and aname == "Code":
                has_code = True
                (code_len,) = struct.unpack_from(">I", data, p + 4)
                code_bytes = data[p + 8 : p + 8 + code_len]
                invokes, fields = extract_code_refs(code_bytes, cp)
            p += alen
        return anns, invokes, fields, has_code, p

    (fcnt,) = struct.unpack_from(">H", data, pos)
    pos += 2
    fields = {}
    for _ in range(fcnt):
        facc, fn_idx, fd_idx = struct.unpack_from(">HHH", data, pos)
        pos += 6
        fanns, _inv, _fld, _hc, pos = parse_attrs(pos, collect_code=False)
        fields[(utf8(fn_idx), utf8(fd_idx))] = {"access": facc, "anns": fanns}

    (mcnt,) = struct.unpack_from(">H", data, pos)
    pos += 2
    methods = {}
    for _ in range(mcnt):
        macc, mn_idx, md_idx = struct.unpack_from(">HHH", data, pos)
        pos += 6
        manns, minv, mfld, mhc, pos = parse_attrs(pos, collect_code=True)
        methods[(utf8(mn_idx), utf8(md_idx))] = {
            "access": macc,
            "anns": manns,
            "invokes": minv,
            "field_refs": mfld,
            "has_code": mhc,
        }

    canns, _cinv, _cfld, _chc, pos = parse_attrs(pos, collect_code=False)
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
            for (n, d), minfo in c["methods"].items():
                if n == mname:
                    found.append((cur, n, d, minfo))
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


def match_target_methods(jar: JarIndex, tgt: str, method_specs: list[str], arg_prefix: str | None) -> list[tuple[str, str, str, dict]]:
    matched = []
    for spec in method_specs:
        sm = re.match(r"^(?:L[^;]+;)?([^\(\*]+)(\*?)(?:\(([^\)]*)\)(.+))?$", spec)
        if not sm:
            continue
        sname, _wc, sargs, sret = sm.group(1), sm.group(2), sm.group(3), sm.group(4)
        cands = jar.find_methods_in_hierarchy(tgt, sname)
        if sargs is not None:
            full_d = f"({sargs}){sret}"
            matched.extend(c for c in cands if c[2] == full_d)
        elif arg_prefix is not None and arg_prefix != "()":
            matched.extend(c for c in cands if c[2].startswith(arg_prefix))
        else:
            matched.extend(cands)
    return matched


def callsite_matches_invoke(jar: JarIndex, target_methods: list[tuple[str, str, str, dict]], owner: str, imname: str, imdesc: str) -> bool:
    for _cls, _mn, _md, minfo in target_methods:
        for ref_owner, ref_name, ref_desc in minfo.get("invokes", ()):
            if ref_name != imname or ref_desc != imdesc:
                continue
            if ref_owner == owner:
                return True
            cur = ref_owner
            seen = set()
            while cur and cur != "java/lang/Object" and cur not in seen:
                seen.add(cur)
                c = jar.get_class(cur)
                if not c:
                    break
                if owner == cur or owner in c["ifaces"]:
                    return True
                cur = c["super"]
    return False


def callsite_matches_field(jar: JarIndex, target_methods: list[tuple[str, str, str, dict]], owner: str, ifname: str, ifdesc: str) -> bool:
    for _cls, _mn, _md, minfo in target_methods:
        for ref_owner, ref_name, ref_desc in minfo.get("field_refs", ()):
            if ref_name != ifname or ref_desc != ifdesc:
                continue
            if ref_owner == owner:
                return True
            cur = ref_owner
            seen = set()
            while cur and cur != "java/lang/Object" and cur not in seen:
                seen.add(cur)
                c = jar.get_class(cur)
                if not c:
                    break
                if owner == cur:
                    return True
                cur = c["super"]
    return False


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

        group_hits: dict[tuple[str, str], list[tuple[bool, bool, int, str]]] = {}

        for (mname, mdesc), minfo in mc["methods"].items():
            for at, avals in minfo["anns"]:
                if at == "Lorg/spongepowered/asm/mixin/Shadow;":
                    checked_members += 1
                    if not any(d == mdesc for (_, _, d, _) in fabric.find_methods_in_hierarchy(tgt, mname)):
                        issues.append(f"[FABRIC MISSING @Shadow METHOD] {mc['this']}: {tgt}.{mname}{mdesc}")
                    if not any(d == mdesc for (_, _, d, _) in neoforge.find_methods_in_hierarchy(tgt, mname)):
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
                    if not any(d == mdesc for cand in candidates for (_, _, d, _) in fabric.find_methods_in_hierarchy(tgt, cand)):
                        issues.append(f"[FABRIC MISSING @Invoker METHOD] {mc['this']}.{mname}{mdesc} -> {tgt}")
                    if not any(d == mdesc for cand in candidates for (_, _, d, _) in neoforge.find_methods_in_hierarchy(tgt, cand)):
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
                    f_matched = match_target_methods(fabric, tgt, method_specs, arg_prefix)
                    n_matched = match_target_methods(neoforge, tgt, method_specs, arg_prefix)
                    f_any_spec = len(f_matched) > 0
                    n_any_spec = len(n_matched) > 0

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

                    f_full_hit = f_any_spec
                    n_full_hit = n_any_spec
                    group_key_detail = "METHOD"

                    for _, at_dict in at_list:
                        at_kind = at_dict.get("value", "")
                        at_tgt = at_dict.get("target", "")
                        if at_kind == "INVOKE" and at_tgt:
                            group_key_detail = f"INVOKE:{at_tgt}"
                            tm = re.match(r"^L([^;]+);([^\(]+)(\([^\)]*\).+)$", at_tgt)
                            if tm:
                                owner, imname, imdesc = tm.group(1), tm.group(2), tm.group(3)
                                group_key_detail = f"INVOKE:{owner};{imname}"
                                checked_members += 1
                                f_decl = any(d == imdesc for (_, _, d, _) in fabric.find_methods_in_hierarchy(owner, imname))
                                n_decl = any(d == imdesc for (_, _, d, _) in neoforge.find_methods_in_hierarchy(owner, imname))
                                if not f_decl and require_val != 0:
                                    issues.append(f"[FABRIC @At INVOKE MISSING] {mc['this']}.{mname}: {at_tgt}")
                                if not n_decl and require_val != 0:
                                    issues.append(f"[NEOFORGE @At INVOKE MISSING] {mc['this']}.{mname}: {at_tgt}")
                                f_cs = f_any_spec and callsite_matches_invoke(fabric, f_matched, owner, imname, imdesc)
                                n_cs = n_any_spec and callsite_matches_invoke(neoforge, n_matched, owner, imname, imdesc)
                                if not f_cs:
                                    f_full_hit = False
                                    if require_val != 0:
                                        issues.append(
                                            f"[FABRIC @At INVOKE CALLSITE MISSING] {mc['this']}.{mname}: {at_tgt} not invoked inside {method_specs}"
                                        )
                                if not n_cs:
                                    n_full_hit = False
                                    if require_val != 0:
                                        issues.append(
                                            f"[NEOFORGE @At INVOKE CALLSITE MISSING] {mc['this']}.{mname}: {at_tgt} not invoked inside {method_specs}"
                                        )
                        elif at_kind == "FIELD" and at_tgt:
                            group_key_detail = f"FIELD:{at_tgt}"
                            tm = re.match(r"^L([^;]+);([^:]+):(.+)$", at_tgt)
                            if tm:
                                owner, ifname, ifdesc = tm.group(1), tm.group(2), tm.group(3)
                                checked_members += 1
                                f_decl = fabric.find_field_in_hierarchy(owner, ifname, ifdesc) is not None
                                n_decl = neoforge.find_field_in_hierarchy(owner, ifname, ifdesc) is not None
                                if not f_decl and require_val != 0:
                                    issues.append(f"[FABRIC @At FIELD MISSING] {mc['this']}.{mname}: {at_tgt}")
                                if not n_decl and require_val != 0:
                                    issues.append(f"[NEOFORGE @At FIELD MISSING] {mc['this']}.{mname}: {at_tgt}")
                                f_cs = f_any_spec and callsite_matches_field(fabric, f_matched, owner, ifname, ifdesc)
                                n_cs = n_any_spec and callsite_matches_field(neoforge, n_matched, owner, ifname, ifdesc)
                                if not f_cs:
                                    f_full_hit = False
                                    if require_val != 0:
                                        issues.append(
                                            f"[FABRIC @At FIELD REF MISSING] {mc['this']}.{mname}: {at_tgt} not accessed inside {method_specs}"
                                        )
                                if not n_cs:
                                    n_full_hit = False
                                    if require_val != 0:
                                        issues.append(
                                            f"[NEOFORGE @At FIELD REF MISSING] {mc['this']}.{mname}: {at_tgt} not accessed inside {method_specs}"
                                        )
                        elif at_kind:
                            group_key_detail = f"{at_kind}"

                    gk = (at, group_key_detail)
                    group_hits.setdefault(gk, []).append((f_full_hit, n_full_hit, require_val, mname))

        for (at, detail), entries in group_hits.items():
            if any(req == 0 for (_, _, req, _) in entries):
                if not any(fh for (fh, _, _, _) in entries):
                    names = [nm for (_, _, _, nm) in entries]
                    issues.append(f"[FABRIC NO MATCHING OPTIONAL VARIANT] {mc['this']} -> {tgt} {at} {detail} ({names})")
                if not any(nh for (_, nh, _, _) in entries):
                    names = [nm for (_, _, _, nm) in entries]
                    issues.append(f"[NEOFORGE NO MATCHING OPTIONAL VARIANT] {mc['this']} -> {tgt} {at} {detail} ({names})")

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

    bad_callsite = {
        "this": "dev/itsuki/anvil/mixin/SelfTestCallsiteMixin",
        "super": "java/lang/Object",
        "ifaces": [],
        "fields": {},
        "anns": [
            (
                "Lorg/spongepowered/asm/mixin/Mixin;",
                {"value": ["Lnet/minecraft/client/renderer/LevelRenderer;"]},
            )
        ],
        "methods": {
            ("anvilBadCallsite", "()V"): {
                "access": 2,
                "anns": [
                    (
                        "Lorg/spongepowered/asm/mixin/injection/Redirect;",
                        {
                            "method": ["compileSections"],
                            "at": [
                                (
                                    "Lorg/spongepowered/asm/mixin/injection/At;",
                                    {
                                        "value": "INVOKE",
                                        "target": "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;compileSync(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V",
                                    },
                                )
                            ],
                        },
                    )
                ],
            }
        },
    }
    _, _, iss = audit_mixin_class(bad_callsite, fabric, neoforge)
    assert any("NEOFORGE @At INVOKE CALLSITE MISSING" in x for x in iss), iss
    assert not any("FABRIC @At INVOKE CALLSITE MISSING" in x for x in iss), iss

    bad_opt = {
        "this": "dev/itsuki/anvil/mixin/SelfTestOptionalMixin",
        "super": "java/lang/Object",
        "ifaces": [],
        "fields": {},
        "anns": [
            (
                "Lorg/spongepowered/asm/mixin/Mixin;",
                {"value": ["Lnet/minecraft/client/renderer/chunk/SectionCompiler;"]},
            )
        ],
        "methods": {
            ("anvilOnlyFabric", "()V"): {
                "access": 2,
                "anns": [
                    (
                        "Lorg/spongepowered/asm/mixin/injection/Redirect;",
                        {
                            "method": ["compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;"],
                            "at": [
                                (
                                    "Lorg/spongepowered/asm/mixin/injection/At;",
                                    {
                                        "value": "INVOKE",
                                        "target": "Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;build()Lcom/mojang/blaze3d/vertex/MeshData;",
                                    },
                                )
                            ],
                            "require": 0,
                        },
                    )
                ],
            }
        },
    }
    _, _, iss = audit_mixin_class(bad_opt, fabric, neoforge)
    assert any("NEOFORGE NO MATCHING OPTIONAL VARIANT" in x for x in iss), iss
    assert not any("FABRIC NO MATCHING OPTIONAL VARIANT" in x for x in iss), iss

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
        print("  OK self-test controls verified (missing class, @Shadow field, @Inject target, @At INVOKE, callsite bytecode, optional pair liveness, and clean NeoForge JAR fallback verified)")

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
        f"{total_targets} @Mixin targets, {total_members} bindings across {args.fabric_jar.name} and {args.neoforge_jar.name}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
