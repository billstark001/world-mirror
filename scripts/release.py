"""Plan and verify releases. Only the github and modrinth commands can write remotely."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from urllib.parse import quote
from urllib.request import Request, urlopen
import zipfile

VERSION = r"\d+\.\d+\.\d+(?:-[a-zA-Z0-9]+(?:[.-][a-zA-Z0-9]+)*)?"
GAME = r"\d+\.\d+(?:\.\d+)?(?:-[a-z0-9.-]+)?"
BUNDLE = Path("build/release-bundle")
ROOT = Path(__file__).resolve().parents[1]


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(path, algorithm="sha256"):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def output(key, value):
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
            print(key + "=" + value, file=stream)


def changelog_section(text, version):
    headings = list(re.finditer(r"^## (.+)$", text, re.M))
    for index, heading in enumerate(headings):
        match = re.match(r"\[?v?(" + VERSION + r")(?:\]|\s|$)", heading[1])
        if not match:
            continue  # Unreleased and separately versioned components.
        require(match[1] in (version, version.partition("-")[0]),
                "The first released changelog section must match mod_version")
        end = headings[index + 1].start() if index + 1 < len(headings) else len(text)
        body = re.split(r"^---\s*$", text[heading.end():end], flags=re.M)[0].strip()
        require(body, "The release changelog is empty")
        return body
    raise ValueError("Missing released changelog section")


def identity(root, tag):
    props = {}
    for line in (root / "gradle.properties").read_text(encoding="utf-8").splitlines():
        if line.lstrip().startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        require(k.strip() not in props, "Duplicate Gradle property: " + k)
        props[k.strip()] = v.strip()
    version = props["mod_version"]
    tag = "v" + version if tag is None else tag
    match = re.fullmatch(r"(?:mc-(\d+\.\d+)-|supplement-(\d+)-)?v(" + VERSION + ")", tag)
    require((match and match[3] == version) or
            (match and props.get("mod_id") == "worldmirror" and
             match[3].partition("-")[0] == version and
             re.fullmatch(r"\d+\.\d+\.\d+-(?:alpha|beta|rc)(?:\.?\d+)?", match[3])),
            "Release tag must match mod_version")
    return props, tag, match[3], match[1]


def key(row):
    return row["loader"] + "-" + row["minecraft"]


def select(rows, targets, series=None):
    if series:
        require(not targets, "Series tags already select their targets")
        targets = "series-" + series
    if not targets:
        return rows
    tokens = targets.split(",")
    selected = []
    for token in tokens:
        if re.fullmatch(r"series-\d+\.\d+", token):
            pattern = re.escape(token[7:]) + r"(?:\.\d+)?"
            found = [r for r in rows if re.fullmatch(pattern, r["minecraft"])]
            require(found, "No stable Minecraft targets for " + token)
        else:
            found = [r for r in rows if key(r) == token]
            require(found, "Unknown binary target: " + token)
        for row in found:
            require(row not in selected, "Duplicate target: " + token)
            selected.append(row)
    return selected


def matrix(root, props, version):
    manifest = read_json(root / "build/target-manifest.json")
    mod_id = props.get("mod_id", props["archives_base_name"])
    require(manifest["modId"] == mod_id and manifest["version"] == version, "Stale target manifest")
    rows = manifest["targets"]
    require(rows, "Empty target manifest")
    names, coverage = set(), set()
    for row in rows:
        mc, loader = row["minecraft"], row["loader"]
        require(loader in ("fabric", "neoforge") and re.fullmatch(GAME, mc), "Invalid target")
        filename = row["filename"]
        expected = f"{props['archives_base_name']}-{version}+{mc}-{loader}.jar"
        require(re.fullmatch(r"[\w.+-]+\.jar", filename) and filename == expected and filename not in names,
                "Duplicate or invalid filename: " + filename)
        names.add(filename)
        games = row["gameVersions"]
        require(isinstance(games, list) and mc in games, "Missing build Minecraft version")
        for game in games:
            pair = loader, game
            require(re.fullmatch(GAME, game) and pair not in coverage,
                    f"Invalid or overlapping coverage: {pair}")
            coverage.add(pair)
        require(isinstance(row["dependencies"], list) and
                all(re.fullmatch(r"[\w.-]+\((required|optional|embedded|incompatible)\)", d)
                    for d in row["dependencies"]), "Invalid dependencies")
    return rows


def gh(*args, optional=False):
    cmd = ["gh", "release", *args, "--repo", os.environ["GITHUB_REPOSITORY"]]
    result = subprocess.run(cmd, check=False, capture_output=True, text=True, encoding="utf-8")
    if result.returncode:
        if optional and "release not found" in result.stderr.lower():
            return None
        raise ValueError(result.stderr.strip() or "GitHub release command failed")
    return result.stdout


def view(tag, optional=False):
    data = gh("view", tag, "--json", "assets,body,isImmutable,isDraft,tagName,name", optional=optional)
    return json.loads(data) if data else None


def existing_hashes(release):
    return {a["name"]: a.get("digest") for a in release["assets"]}


def admits(predicate, game):
    """Check the stable Fabric/Maven forms emitted by this project. Fail closed on new syntax."""
    if isinstance(predicate, list):
        return any(admits(p, game) for p in predicate)
    if predicate in (game, "[" + game + "]", "*"):
        return True

    def parts(value):
        if not re.fullmatch(r"\d+\.\d+(?:\.\d+)?", value):
            raise ValueError("Unsupported runtime version " + value)
        return tuple(map(int, value.split("."))) + (0,) * (2 - value.count("."))

    if re.fullmatch(r"\[[\d.]+\]", predicate):
        return False
    v = parts(game)
    if predicate.startswith(("(", "[")) and predicate.endswith(("]", ")")) and "," in predicate:
        lower, upper = (s.strip() for s in predicate[1:-1].split(","))
        return ((not lower or v > parts(lower) or predicate[0] == "[" and v == parts(lower))
                and (not upper or v < parts(upper) or predicate[-1] == "]" and v == parts(upper)))
    for token in predicate.split():
        match = re.fullmatch(r"(~|>=|<=|>|<|=)?(\d+\.\d+(?:\.\d+)?)(-?)", token)
        require(match and (not match[3] or match[1] in ("<", ">=")), "Unsupported range: " + predicate)
        bound = parts(match[2])
        if not {"~": v[:2] == bound[:2] and v >= bound, ">=": v >= bound, "<=": v <= bound,
                ">": v > bound, "<": v < bound, "=": v == bound}[match[1] or "="]:
            return False
    return bool(predicate.strip())


def check_jar(path, row, mod_id, version):
    import tomllib
    with zipfile.ZipFile(path) as jar:
        require(len(jar.namelist()) == len(set(jar.namelist())), "Duplicate JAR entries")
        if row["loader"] == "fabric":
            meta = json.loads(jar.read("fabric.mod.json"))
            require(meta["id"] == mod_id, "Unexpected Fabric mod")
            predicate = meta["depends"]["minecraft"]
        else:
            meta = tomllib.loads(jar.read("META-INF/neoforge.mods.toml").decode())
            predicate = next(d["versionRange"] for d in meta["dependencies"][mod_id]
                             if d["modId"] == "minecraft")
            meta = next(m for m in meta["mods"] if m["modId"] == mod_id)
        require(meta["version"] == f"{version}+{row['minecraft']}-{row['loader']}", "Wrong JAR version")
        require(all(admits(predicate, g) for g in row["gameVersions"]),
                f"Runtime pin excludes a listed version: {predicate}")


def prepare(root, tag=None, source_commit="", *, mode="release", targets="", tested_hash="",
            from_github=False):
    root = root.resolve()
    props, tag, version, series = identity(root, tag)
    require(mode in ("release", "supplement", "extend", "retry"), "Invalid mode")
    if mode == "release":
        require(not targets, "Use supplement for partial builds")
    if mode in ("supplement", "extend"):
        require(targets and not series, "Select explicit targets")
    rows = matrix(root, props, version)
    selected = select(rows, targets if mode != "retry" else "", series if mode == "release" else None)
    if mode == "extend":
        require(len(selected) == 1 and len(selected[0]["gameVersions"]) > 1
                and re.fullmatch("[0-9a-f]{64}", tested_hash),
                "Extend requires one shared binary and its tested SHA-256")
    if mode in ("extend", "retry"):
        require(from_github, "Use original GitHub assets for extend/retry")
    base = root / BUNDLE
    require(not base.is_symlink() and base.resolve().parent == (root / "build").resolve(),
            "Unsafe bundle directory")
    base.mkdir(parents=True, exist_ok=True)
    previous = list(base.iterdir())
    for old in previous:
        require(old.is_file() and not old.is_symlink() and (
            old.name in {"SHA256SUMS", "manifest.json", "release-notes.md"}
            or old.name.startswith(props["archives_base_name"] + "-") and old.suffix == ".jar"),
            "Unexpected bundle file: " + old.name)
    for old in previous:
        old.unlink()

    notes = changelog_section((root / "CHANGELOG.md").read_text(encoding="utf-8"), version)
    name = props.get("mod_name", props["archives_base_name"]) + " v" + version
    if series or mode in ("supplement", "extend"):
        games = ", ".join(dict.fromkeys(v for row in selected for v in row["gameVersions"]))
        name += " for Minecraft " + games
        notes = "Minecraft support for v" + version + " on " + games + "\n\n" + "\n".join(
            "- " + r["loader"] + " - " + ", ".join(r["gameVersions"]) for r in selected)
        repo = os.getenv("GITHUB_REPOSITORY")
        source = f"[{source_commit}](https://github.com/{repo}/commit/{source_commit})" if repo else source_commit
        notes += "\n\nCompatibility source: " + source
        if repo and tag.startswith("supplement-"):
            notes += f"\n\n[Base release](https://github.com/{repo}/releases/tag/v{version})"
    if props.get("release_installation"):
        notes += "\n\n## Installation\n\n" + props["release_installation"]

    if from_github:
        remote = view(tag)
        require(not remote.get("isDraft"), "Cannot synchronize an unpublished draft")
        hashes = existing_hashes(remote)
        if mode == "retry":
            # The current matrix can group files which older releases shipped separately.
            original = {}
            for filename, expected in hashes.items():
                if not re.fullmatch(r"manifest(?:-[0-9a-f]{16})?\.json", filename):
                    continue
                raw = gh("download", tag, "--pattern", filename, "--output", "-")
                require("sha256:" + hashlib.sha256(raw.encode()).hexdigest() == expected,
                        "Invalid original manifest digest")
                previous_bundle = json.loads(raw)
                require(previous_bundle["tag"] == tag and previous_bundle["version"] == version,
                        "Original manifest tag/version mismatch")
                for item in previous_bundle["artifacts"]:
                    asset_name = item["file"]
                    require(hashes.get(asset_name) == "sha256:" + item["sha256"], "Original asset mismatch")
                    deps = item["dependencies"]
                    original[asset_name] = dict(item, filename=asset_name,
                                          dependencies=deps.splitlines() if isinstance(deps, str) else deps,
                                          gameVersions=item.get("gameVersions", [item["minecraft"]]))
            # A legacy JAR without a release manifest has no audited coverage
            # beyond its build target. Only extend may add claims to that file.
            all_rows = {r["filename"]: dict(r, gameVersions=[r["minecraft"]]) for r in rows}
            all_rows.update(original)
            selected = select(list(all_rows.values()), targets)
            if not targets:
                selected = [r for r in selected if r["filename"] in hashes]
            require(selected, "No matching original assets")
            name = remote.get("name") or props.get("mod_name", props["archives_base_name"]) + " v" + version
            notes = remote["body"] or notes
    else:
        dist = root / "build/distributions"
        expected = {r["filename"] for r in (rows if series else selected)}
        require({p.name for p in dist.glob("*.jar")} == expected, "Distribution matrix mismatch")

    artifacts = []
    for r in selected:
        file = r["filename"]
        require(re.fullmatch(r"[\w.+-]+\.jar", file) and r["loader"] in ("fabric", "neoforge")
                and re.fullmatch(GAME, r["minecraft"]) and r["gameVersions"]
                and all(re.fullmatch(GAME, g) for g in r["gameVersions"]), "Invalid release artifact")
        dest = base / file
        if from_github:
            require(file in hashes, "Missing original asset: " + file)
            gh("download", tag, "--pattern", file, "--dir", str(base))
            require(hashes[file] == "sha256:" + digest(dest), "Remote digest mismatch: " + file)
        else:
            shutil.copyfile(dist / file, dest)
        check_jar(dest, r, props.get("mod_id", props["archives_base_name"]), version)
        sha = digest(dest)
        if mode == "extend":
            require(sha == tested_hash, "Tested SHA-256 does not match the published JAR")
        artifacts.append(dict(r, file=file, sha256=sha, sha512=digest(dest, "sha512")))
    channel = "release" if "-" not in version else "alpha" if "-alpha" in version else "beta"
    result = dict(version=version, tag=tag, release_name=name, mode=mode, channel=channel,
                  prerelease=channel != "release", source_commit=source_commit, artifacts=artifacts)
    (base / "manifest.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8", newline="\n")
    (base / "release-notes.md").write_text(notes.strip() + "\n", encoding="utf-8", newline="\n")
    (base / "SHA256SUMS").write_text("".join(
        f"{r['sha256']}  {r['file']}\n" for r in sorted(artifacts, key=lambda r: r["file"])),
        encoding="utf-8", newline="\n")
    return result


def github(bundle, preview=False):
    tag, mode = bundle["tag"], bundle["mode"]
    if mode == "supplement" and tag.startswith("supplement-"):
        base = view("v" + bundle["version"])
        require(not base["isDraft"], "Base release must be published first")
        published = existing_hashes(base)
        require(all(a["file"] not in published for a in bundle["artifacts"]),
                "Supplement duplicates a base release file")
    remote = view(tag, optional=mode == "release" or tag.startswith("supplement-"))
    separate = not tag.startswith("v")
    if remote is None:
        if preview:
            print(f"GitHub: new release {tag} with {len(bundle['artifacts'])} JARs")
            return
        args = ["create", tag, "--draft", "--verify-tag", "--title", bundle["release_name"],
                "--notes-file", str(BUNDLE / "release-notes.md")]
        if bundle["prerelease"]:
            args.append("--prerelease")
        if separate:
            args.append("--latest=false")
        gh(*args)
        remote = view(tag)
    require(not remote["isDraft"] or mode == "release" or (mode == "supplement" and separate),
            "Cannot synchronize an unpublished draft")
    files = [BUNDLE / a["file"] for a in bundle["artifacts"]]
    append = mode == "supplement" and not separate
    if mode in ("supplement", "release"):
        for name in ("manifest.json", "SHA256SUMS"):
            path = BUNDLE / name
            if append:
                batch = digest(BUNDLE / "manifest.json")[:16]
                path = path.with_name(f"{path.stem}-{batch}{path.suffix}")
                if not preview:
                    shutil.copyfile(BUNDLE / name, path)
            files.append(path)
    existing = existing_hashes(remote)
    missing = []
    for path in files:
        if path.name in existing:
            original = (BUNDLE / ("manifest.json" if path.suffix == ".json" else "SHA256SUMS")
                        if append and path.suffix != ".jar" else path)
            require(existing[path.name] == "sha256:" + digest(original),
                    "Refusing to replace existing asset: " + path.name)
        else:
            require(mode in ("release", "supplement") and not remote["isImmutable"],
                    "Missing or locked asset: " + path.name)
            missing.append(str(path))
    if preview:
        print("GitHub: missing", missing, "unchanged", [p.name for p in files if p.name in existing])
        return
    if missing:
        gh("upload", tag, *missing)  # Never --clobber.
    after = view(tag)
    hashes = existing_hashes(after)
    require(all(hashes.get(p.name) == "sha256:" + digest(p) for p in files), "GitHub read-back failed")
    if append or mode == "extend":
        body = after["body"] or ""
        marker = "<!-- compatibility-" + digest(BUNDLE / "manifest.json") + " -->"
        if marker not in body:
            note = (BUNDLE / "release-notes.md").read_text(encoding="utf-8")
            combined = BUNDLE / "updated-notes.md"
            combined.write_text(body.rstrip() + "\n\n" + marker + "\n\n" + note, encoding="utf-8")
            gh("edit", tag, "--notes-file", str(combined))
    if after["isDraft"] and mode in ("release", "supplement"):
        gh("edit", tag, "--draft=false", *(["--latest=false"] if separate else []))
        require(not view(tag)["isDraft"], "Release is still a draft")
    if mode == "supplement" and tag.startswith("supplement-"):
        base_tag = "v" + bundle["version"]
        base_body = view(base_tag)["body"] or ""
        link = f"https://github.com/{os.environ['GITHUB_REPOSITORY']}/releases/tag/{tag}"
        if link not in base_body:
            combined = BUNDLE / "updated-notes.md"
            combined.write_text(base_body.rstrip() + f"\n\n[Supplement {tag}]({link})\n", encoding="utf-8")
            gh("edit", base_tag, "--notes-file", str(combined))


def api(path, data=None):
    headers = {"User-Agent": "ModRelease/1.0 (github.com/" + os.environ["GITHUB_REPOSITORY"] + ")",
               "Content-Type": "application/json"}
    if os.getenv("MODRINTH_TOKEN"):
        headers["Authorization"] = os.environ["MODRINTH_TOKEN"]
    request = Request("https://api.modrinth.com/v2/" + path, headers=headers,
                      data=None if data is None else json.dumps(data).encode(),
                      method="GET" if data is None else "PATCH")
    with urlopen(request, timeout=45) as response:
        return json.loads(response.read() or b"null")


def decide(versions, version, row, mode):
    primary = lambda v: any(f["primary"] and f["hashes"]["sha512"] == row["sha512"] for f in v["files"])
    matches = [v for v in versions if v["version_number"] == version]
    for other in versions:
        if other["version_number"] != version and other["version_number"].split("+")[0] == version.split("+")[0]:
            require(row["loader"] not in other["loaders"]
                    or not set(other["game_versions"]).intersection(row["gameVersions"]),
                    "Another file already covers this Minecraft version and loader")
    if not matches:
        require(mode != "extend", "No existing Modrinth version to extend")
        require(not any(primary(v) for v in versions), "Same file already has another version ID")
        return "upload", None
    require(len(matches) == 1, "Ambiguous Modrinth version number")
    current = matches[0]
    require(current["loaders"] == [row["loader"]] and primary(current), "Loader or primary hash conflict")
    old, requested = set(current["game_versions"]), set(row["gameVersions"])
    if requested <= old:
        return "skip", current
    require(mode == "extend", "Only extend may add game versions to an existing file")
    return "extend", current


def modrinth(bundle, file, confirm):
    row = next(a for a in bundle["artifacts"] if a["file"] == file)
    version = f"{bundle['version']}+{row['minecraft']}-{row['loader']}"
    project = quote(os.environ["MODRINTH_PROJECT_ID"], safe="")
    versions = api(f"project/{project}/version?include_changelog=false")
    action, current = decide(versions, version, row, bundle["mode"])
    if action == "extend" and not confirm:
        games = list(dict.fromkeys(current["game_versions"] + row["gameVersions"]))
        title = f"{bundle['release_name'].split(' for Minecraft ')[0]} for Minecraft {', '.join(games)} ({row['loader']})"
        path = "version/" + quote(current["id"], safe="")
        api(path, {"game_versions": games, "name": title})
        saved = api(path)
        require(saved["id"] == current["id"] and set(saved["game_versions"]) == set(games)
                and decide([saved], version, row, "retry")[0] == "skip", "Modrinth read-back failed")
    if confirm:
        require(action == "skip", "Upload not visible or incorrect")
    print(version, action)
    output("upload", str(action == "upload").lower())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["configure", "plan", "bundle", "preview", "github", "modrinth", "confirm"])
    parser.add_argument("--tag", default=os.getenv("RELEASE_TAG"))
    parser.add_argument("--mode", choices=["release", "supplement", "retry", "extend"],
                        default=os.getenv("RELEASE_MODE", "release"))
    parser.add_argument("--targets", default=os.getenv("RELEASE_TARGETS", ""))
    parser.add_argument("--tested-sha256", default=os.getenv("TESTED_SHA256", ""))
    args = parser.parse_args()
    if args.command == "configure":
        props, tag, version, _ = identity(ROOT, args.tag)
        with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
            print("BUILD_VERSION=" + version, file=env)
        return
    if args.command == "plan":
        props, tag, version, series = identity(ROOT, args.tag)
        rows = matrix(ROOT, props, version)
        if args.mode == "release":
            require(not args.targets, "Use supplement for partial builds")
        if args.mode in ("supplement", "extend"):
            require(args.targets and not series, "Select explicit targets")
        if tag.startswith("supplement-"):
            require(args.mode != "release", "Use supplement mode for a supplement tag")
        selected = select(rows, args.targets if args.mode != "retry" else "", series if args.mode == "release" else None)
        for row in selected:
            print(key(row), "=>", row["filename"], row["gameVersions"])
        output("targets", ",".join(map(key, selected)) if args.mode == "supplement" else "")
        return
    if args.command == "bundle":
        sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        bundle = prepare(ROOT, args.tag, sha, mode=args.mode, targets=args.targets,
                         tested_hash=args.tested_sha256, from_github=args.mode in ("retry", "extend"))
        rows = [{"file": a["file"], "loader": a["loader"], "minecraft": a["minecraft"],
                 "games": "\n".join(a["gameVersions"]), "label": ", ".join(a["gameVersions"]),
                 "dependencies": "\n".join(a["dependencies"])} for a in bundle["artifacts"]]
        output("matrix", json.dumps({"include": rows}, separators=(",", ":")))
        output("version", bundle["version"])
        output("channel", bundle["channel"])
        print(f"Prepared {len(rows)} artifacts for {bundle['tag']} ({args.mode})")
        return
    if args.command != "preview":
        require(os.getenv("PUBLISH_APPROVED") == "true", "Publishing not enabled")
    bundle = read_json(BUNDLE / "manifest.json")
    for row in bundle["artifacts"]:
        require(re.fullmatch(r"[\w.+-]+\.jar", row["file"]) and
                digest(BUNDLE / row["file"]) == row["sha256"] and
                digest(BUNDLE / row["file"], "sha512") == row["sha512"], "Corrupt bundle")
    if args.command == "preview":
        github(bundle, preview=True)
        if os.getenv("MODRINTH_PROJECT_ID"):
            project = quote(os.environ["MODRINTH_PROJECT_ID"], safe="")
            versions = api(f"project/{project}/version?include_changelog=false")
            for row in bundle["artifacts"]:
                number = f"{bundle['version']}+{row['minecraft']}-{row['loader']}"
                print("Modrinth:", number, decide(versions, number, row, bundle["mode"])[0])
    elif args.command == "github":
        github(bundle)
    else:
        modrinth(bundle, os.environ["RELEASE_FILE"], args.command == "confirm")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, StopIteration, zipfile.BadZipFile) as exc:
        sys.exit("Release check failed: " + str(exc))
