# Third-party software shipped inside the ebx-data-catalog war

The war built by `tools/package.sh` carries five jars in `WEB-INF/lib` so that the module starts on a standard ON EBX installation
(whose `lib/` has none of them). Each is distributed under the **Apache License, Version 2.0**; the module's own licence is in `LICENSE`.

| Jar | Version | Project | SHA-256 |
|---|---|---|---|
| `jackson-core-2.18.12.jar` | 2.18.12 | FasterXML Jackson (https://github.com/FasterXML/jackson-core) | `367afb4be3efa8a1636200b5faefb67d7d0a1b730f64ec55a971229cb673bc23` |
| `jackson-databind-2.18.12.jar` | 2.18.12 | FasterXML Jackson (https://github.com/FasterXML/jackson-databind) | `02b62d64819bc1dbad7f1195c805f950ab3dceef1a479d0e9c55d99b7a04c255` |
| `jackson-annotations-2.18.12.jar` | 2.18.12 | FasterXML Jackson (https://github.com/FasterXML/jackson-annotations) | `143b94dd8caa3d5eb4417672f7d00472cec33626cbcb0fd35f0616de0dbccabf` |
| `jackson-dataformat-yaml-2.18.12.jar` | 2.18.12 | FasterXML Jackson (https://github.com/FasterXML/jackson-dataformats-text); writes the YAML data contract of an output port | `a9ac98af0e0a3e3f2e9491abb8b55a1b431415397ce4e5e215622755a4506871` |
| `snakeyaml-2.3.jar` | 2.3 | SnakeYAML (https://bitbucket.org/snakeyaml/snakeyaml), required by `jackson-dataformat-yaml`; used to write YAML only | `63a76fe66b652360bd4c2c107e6f0258daa7d4bb492008ba8c26fcd230ff9146` |

The hashes are the ones `tools/package.sh` checks (`tools/embedded-jars.sha256`, which also holds the Maven coordinates); the package refuses a jar that differs. Version 1.4.0 shipped Jackson 2.14.2 and SnakeYAML 1.33; they were replaced in 1.4.1 (OSV advisories, see `ebx-data-catalog/docs/RELEASE-NOTES.md`). Downloaded from Maven Central (`https://repo1.maven.org/maven2/`) on 2026-11-12.

The full text of the Apache License 2.0 and the `NOTICE` files of the Jackson jars are written by `tools/package.sh` into the war
(`META-INF/licenses/`) and into the zip (`licenses/`), taken from the jars themselves. SnakeYAML: Copyright (c) 2008, SnakeYAML
contributors, Apache License 2.0 (the jar carries no separate notice file).
