#!/usr/bin/env python3
# RupeeX: packs the on-device packer's assets (pack/tools.zip, pack/python.zip, pack/version.txt) into a stage
# folder, deterministically (fixed timestamps: the same tree makes the same zips, and version.txt is their digest).
#
# tools.zip is the repository's Python tools at their repository paths (scripts/, dm/tools/, dm/gfx/tools/, the
# nvn headers the shader chain digests, dm/games' helpers): the phone's embedded CPython runs them unchanged
# (pack_android.py --in-process, shader_split.py, vk_android_build.py, patch_nso.py and everything they import).
# A game's profile tables are NOT here: they come from the game's signed RupeeX kit (rupeex-kits), copied over
# dm/games/<title ID>/ at pack time, so this zip stays game-independent for data. Per-profile CODE does travel
# here ('dm/games/*/*.py', the rewriter's patches.py of each game): kits are data-only by rule, and patch_nso.py
# loads patches.py from ../games/*/patches.py beside itself, so without them the phone's rewrite of those
# games would silently run unpatched.
#
# python.zip is the staged CPython home (lib/python3.14/... with site-packages capstone and lz4), as
# android/ondevice/build.sh / the pack-stage workflow make it.
#
# Usage: make_tools_zip.py --repo <root> --python-home <dir> --out <stage/assets/pack>
import argparse
import glob
import hashlib
import os
import sys
import zipfile

FIXED_TIME = (1980, 1, 1, 0, 0, 0)


def zip_bytes(entries):
    """entries: [(arcname, bytes)] -> deterministic zip bytes (sorted, fixed timestamps)."""
    import io
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(entries):
            info = zipfile.ZipInfo(name, FIXED_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, data)
    return buf.getvalue()


def tool_files(repo):
    pats = [
        'scripts/*.py',
        'dm/tools/*.py',
        'dm/gfx/tools/*.py',
        'dm/gfx/tools/*.tsv',
        'dm/gfx/tools/vk_android_spv_native/*.c',
        'dm/gfx/tools/vk_android_spv_native/*.h',
        'dm/gfx/nvn/*.h',
        'dm/games/*.py',
        'dm/games/*/*.py',   # per-profile rewriter code (patches.py): travels in the APK, never in a kit
        'dm/peanuts/**/*.py',   # pack_android.py's rewrite reuse and friends (dm/peanuts/reuse/)
    ]
    out = []
    for pat in pats:
        for path in sorted(glob.glob(os.path.join(repo, pat), recursive=True)):
            if '__pycache__' in path or path.endswith('.pyc') or '/tests/' in path.replace(os.sep, '/'):
                continue
            arc = os.path.relpath(path, repo).replace(os.sep, '/')
            out.append((arc, open(path, 'rb').read()))
    # dmsh_chain.version() hashes its FILES (dmsh_pull.metal, the translator sources, the lock, Ryujinx's
    # shader sources...): take that list from the tool itself so it can never drift from the zip.
    try:
        sys.path.insert(0, os.path.join(repo, 'dm', 'gfx', 'tools'))
        import dmsh_chain
        seen = {n for n, _ in out}
        for f in dmsh_chain.FILES:
            path = os.path.normpath(os.path.join(repo, 'dm', 'gfx', f))
            arc = os.path.relpath(path, repo).replace(os.sep, '/')
            if arc in seen:
                continue
            if not os.path.isfile(path):
                sys.exit('[RED] make_tools_zip: chain file missing in the tree: ' + arc)
            out.append((arc, open(path, 'rb').read()))
            seen.add(arc)
    except ImportError:
        sys.exit('[RED] make_tools_zip: cannot import dmsh_chain from the tree')
    # The translator library's tree digest (xlate_tree.py) hashes every .cs/.csproj of the translator and the
    # Ryujinx projects it compiles from: the phone recomputes it over this zip and refuses a mismatch, so the
    # full set (not only dmsh_chain's fifteen) has to be here too.
    try:
        import xlate_tree
        seen = {n for n, _ in out}
        for rel in xlate_tree.files():
            if rel in seen:
                continue
            path = os.path.join(repo, rel.replace('/', os.sep))
            if not os.path.isfile(path):
                sys.exit('[RED] make_tools_zip: xlate tree file missing in the tree: ' + rel)
            out.append((rel, open(path, 'rb').read()))
            seen.add(rel)
    except ImportError:
        sys.exit('[RED] make_tools_zip: cannot import xlate_tree from the tree')
    must = ['scripts/pack_android.py', 'scripts/pack_dump.py', 'dm/tools/patch_nso.py',
            'dm/gfx/tools/shader_split.py', 'dm/gfx/tools/vk_android_build.py', 'dm/gfx/tools/vk_android_same.tsv',
            'dm/gfx/tools/vk_android_spv_native/spvn.c', 'dm/gfx/nvn/dmsh_chain_vk.h', 'dm/gfx/nvn/dmsh_abi_vk.h',
            'dm/gfx/tools/dmsh_chain.lock', 'dm/ios/tools/ios_metal.py']
    have = {n for n, _ in out}
    missing = [m for m in must if m not in have]
    if missing:
        sys.exit('[RED] make_tools_zip: missing required tool files: ' + ', '.join(missing))
    return out


def python_files(home):
    out = []
    for root, dirs, files in os.walk(home):
        dirs[:] = [d for d in dirs if d != '__pycache__']
        for f in sorted(files):
            path = os.path.join(root, f)
            if path.endswith('.pyc'):
                continue
            arc = os.path.relpath(path, home).replace(os.sep, '/')
            out.append((arc, open(path, 'rb').read()))
    if not any(n.endswith('lib/python3.14/os.py') for n, _ in out):
        sys.exit('[RED] make_tools_zip: %s holds no lib/python3.14 (not a CPython home)' % home)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--repo', required=True)
    ap.add_argument('--python-home', required=True, help='folder holding lib/python3.14 (the staged Python home)')
    ap.add_argument('--out', required=True, help='stage assets/pack folder to write')
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    tools = zip_bytes(tool_files(a.repo))
    python = zip_bytes(python_files(a.python_home))
    version = hashlib.sha256(tools + python).hexdigest()[:16]
    open(os.path.join(a.out, 'tools.zip'), 'wb').write(tools)
    open(os.path.join(a.out, 'python.zip'), 'wb').write(python)
    open(os.path.join(a.out, 'version.txt'), 'w').write(version + '\n')
    print('tools.zip  %8d bytes' % len(tools))
    print('python.zip %8d bytes' % len(python))
    print('version    %s' % version)


if __name__ == '__main__':
    main()
