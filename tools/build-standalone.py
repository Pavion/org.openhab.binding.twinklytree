#!/usr/bin/env python3
# Copyright (c) 2010-2026 Contributors to the openHAB project
# SPDX-License-Identifier: EPL-2.0

"""Build and test a Java 21 / openHAB 5.3.0.M1-compatible binding without a reactor checkout.

Dependencies are pinned and downloaded only from Maven Central and openHAB's
artifact repository. A Java 21 runtime and Python 3 are required; compilation
uses Eclipse ECJ, as the openHAB parent does. No device is contacted.
"""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import zipfile

PROJECT = Path(__file__).resolve().parents[1]
CENTRAL = "https://repo.maven.apache.org/maven2/"
OPENHAB = "https://openhab.jfrog.io/artifactory/libs-milestone/"
OPENHAB_VERSION = "5.3.0.M1"
BUNDLE_VERSION = "5.3.0.music1"
ARTIFACTS = {
    name + ".jar": OPENHAB + "org/openhab/core/bundles/" + name + "/" + OPENHAB_VERSION
    + "/" + name + "-" + OPENHAB_VERSION + ".jar"
    for name in ("org.openhab.core", "org.openhab.core.thing", "org.openhab.core.config.core")
}
ARTIFACTS.update({
    "gson.jar": CENTRAL + "com/google/code/gson/gson/2.13.2/gson-2.13.2.jar",
    "jdt-annotations.jar": CENTRAL + "org/eclipse/jdt/org.eclipse.jdt.annotation/2.3.0/org.eclipse.jdt.annotation-2.3.0.jar",
    "slf4j-api.jar": CENTRAL + "org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar",
    "osgi-annotations.jar": CENTRAL + "org/osgi/org.osgi.service.component.annotations/1.5.1/org.osgi.service.component.annotations-1.5.1.jar",
    "osgi-core.jar": CENTRAL + "org/osgi/org.osgi.core/6.0.0/org.osgi.core-6.0.0.jar",
    "junit-console.jar": CENTRAL + "org/junit/platform/junit-platform-console-standalone/1.11.4/junit-platform-console-standalone-1.11.4.jar",
    "ecj.jar": CENTRAL + "org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar",
    "bnd.jar": CENTRAL + "biz/aQute/bnd/biz.aQute.bnd/7.1.0/biz.aQute.bnd-7.1.0.jar",
})


SHA256 = {
    'org.openhab.core.jar': '63fa20e0274ebb574dc499c2329efa8931d267359c7dc1d438f41bde409fcc22',
    'org.openhab.core.thing.jar': 'fd55edf950cc0dd8620e308ad1b16cdc7f0a036c7d1f89191fea54124f727a37',
    'org.openhab.core.config.core.jar': '00b526cb70c2b60b1bba3a963e87191831418f1da9f86fd72e52cd1f82fdca8c',
    'gson.jar': 'dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0',
    'jdt-annotations.jar': 'cd2a1e25ac307acbf0019051300afe524b40f277968d143af7382d6bc8068aad',
    'slf4j-api.jar': '7b751d952061954d5abfed7181c1f645d336091b679891591d63329c622eb832',
    'osgi-annotations.jar': '42c080de090896f45d2a4e980a261d5b6addeee07ec4b201f01de95ab562b448',
    'osgi-core.jar': '1c1bb435eb34cbf1f743653da38f604d45d53fbc95979053768cd3fc293cb931',
    'junit-console.jar': 'b016ef6b1c3454d6d7c2c88ce081dabf289699686af6622d6e4e2e1b54b4a2fc',
    'ecj.jar': '05cc22a24e7982970f63a405fc6c820bc80b806f27f3c5a6236fc475f8f7152b',
    'bnd.jar': 'd68703e97d0950ced1610f8ff5c37c11cc68e67b96d746c3c7375eaa4980210d',
}


def run(arguments):
    subprocess.run(arguments, check=True, cwd=PROJECT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-dir", type=Path)
    args = parser.parse_args()
    target = PROJECT / "target" / "standalone"
    target.mkdir(parents=True, exist_ok=True)
    cache = (args.cache_dir or target / "dependencies").resolve()
    cache.mkdir(parents=True, exist_ok=True)

    def fetch(item):
        name, url = item
        destination = cache / name
        if not destination.exists():
            with urllib.request.urlopen(url, timeout=60) as response:
                content = response.read()
            if not content.startswith(b"PK"):
                raise ValueError("Artifact response is not a JAR: " + name)
            destination.write_bytes(content)
        content = destination.read_bytes()
        if hashlib.sha256(content).hexdigest() != SHA256[name]:
            raise ValueError("Artifact checksum mismatch: " + name)
        with zipfile.ZipFile(destination) as archive:
            if archive.testzip() is not None:
                raise ValueError("Corrupt cached JAR: " + name)
        return name, {"url": url, "sha256": hashlib.sha256(content).hexdigest()}

    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as executor:
        dependencies = dict(executor.map(fetch, ARTIFACTS.items()))
    production = [cache / name for name in ARTIFACTS if name not in ("ecj.jar", "junit-console.jar", "bnd.jar")]
    classes, test_classes = target / "classes", target / "test-classes"
    for directory in (classes, test_classes):
        if directory.exists():
            shutil.rmtree(directory)
        directory.mkdir()
    strict = [
        "-err:+nullAnnot(org.eclipse.jdt.annotation.Nullable|org.eclipse.jdt.annotation.NonNull|org.eclipse.jdt.annotation.NonNullByDefault),+inheritNullAnnot,+nullAnnotConflict,-nullUncheckedConversion",
        "-warn:+null,+inheritNullAnnot,-nullUncheckedConversion,+nullAnnotRedundant,+nullDereference",
    ]
    for source, destination, classpath in (
        ("main", classes, production),
        ("test", test_classes, [classes, *production, cache / "junit-console.jar"]),
    ):
        sources = sorted((PROJECT / "src" / source / "java").rglob("*.java"))
        run(["java", "-jar", str(cache / "ecj.jar"), "-21", "-proc:none", *strict,
             "-cp", os.pathsep.join(map(str, classpath)), "-d", str(destination), *map(str, sources)])
    test_classpath = [classes, test_classes, *production, cache / "junit-console.jar"]
    run(["java", "-jar", str(cache / "junit-console.jar"), "execute", "--class-path",
         os.pathsep.join(map(str, test_classpath)), "--scan-class-path", "--details=summary",
         "--reports-dir", str(target / "test-reports")])

    def bnd_path(path):
        value = str(path).replace("\\", "/")
        if any(character in value for character in (",", ";", "\n", "\r")):
            raise ValueError("Build paths must not contain bnd list separators")
        return value

    bnd_file = target / "standalone.bnd"
    bnd_file.write_text("\n".join([
        "Bundle-SymbolicName: org.openhab.binding.twinklytree",
        "Bundle-Version: " + BUNDLE_VERSION,
        "Bundle-Name: openHAB TwinklyTree Binding with experimental Music controls",
        "Bundle-License: https://www.eclipse.org/legal/epl-2.0/",
        "Automatic-Module-Name: org.openhab.binding.twinklytree",
        "Private-Package: org.openhab.binding.twinklytree.internal",
        "Import-Package: org.eclipse.jdt.annotation.*;resolution:=optional,org.openhab.*;version=!,*",
        "-dsannotations: *",
        "-noimportjava: true",
        "-sources: false",
        "-reproducible: true",
        "-fixupmessages: 'Unused Import-Package instructions';is:=ignore",
        "-classpath: " + ",".join(bnd_path(path) for path in [classes, *production]),
        "-includeresource: " + bnd_path(PROJECT / "src/main/resources") + ",NOTICE=" + bnd_path(PROJECT / "NOTICE"),
        "",
    ]))
    bundle = target / ("org.openhab.binding.twinklytree-" + BUNDLE_VERSION + ".jar")
    run(["java", "-jar", str(cache / "bnd.jar"), "buildx", "-o", str(bundle), str(bnd_file)])
    digest = hashlib.sha256(bundle.read_bytes()).hexdigest()
    with zipfile.ZipFile(bundle) as archive:
        assert any(name.startswith("OSGI-INF/") and name.endswith("Factory.xml") for name in archive.namelist())
        manifest = archive.read("META-INF/MANIFEST.MF").decode().replace("\r\n ", "")
        assert 'com.google.gson;version="[2.13,3)"' in manifest
        assert "JavaSE" in manifest and "version=21" in manifest
        assert not any(name.startswith(("org/junit/", "com/google/gson/")) for name in archive.namelist())
    (target / "build-info.json").write_text(json.dumps({
        "openhab_compile_version": OPENHAB_VERSION, "java_release": 21, "bundle_version": BUNDLE_VERSION,
        "bundle_sha256": digest, "dependencies": dependencies,
    }, indent=2) + "\n")
    print("Built:", bundle)
    print("SHA256:", digest)


if __name__ == "__main__":
    main()
