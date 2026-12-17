#!/usr/bin/env bash
set -euo pipefail

git submodule update --init --recursive

# Python 3.14 for .claude/skills/*/scripts/*.py (expose ~/.local/bin in non-interactive shells).
sed -i '/case \$- in/,/esac/d' "$HOME/.bashrc" 2>/dev/null || true
export PATH="$HOME/.local/bin:$PATH"
command -v python3.14 >/dev/null || uv python install 3.14
grep -qxF 'export PATH="$HOME/.local/bin:$PATH"' "$HOME/.bashrc" 2>/dev/null ||
  echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.bashrc"

# Avoid Maven Central HTTP 429 rate limits on shared cloud IPs.
mkdir -p "$HOME/.gradle/init.d"
cat > "$HOME/.gradle/init.d/maven-central-mirror.gradle" <<'EOF'
def mirror = 'https://maven-central.storage-download.googleapis.com/maven2'
gradle.beforeSettings { it.pluginManagement.repositories { maven { url = mirror }; gradlePluginPortal() } }
gradle.allprojects {
    [buildscript.repositories, repositories]*.all {
        if (it instanceof MavenArtifactRepository && it.url.host in ['repo.maven.apache.org', 'repo1.maven.org']) {
            it.url = uri(mirror)
        }
    }
}
EOF

# Warm the Gradle wrapper, foojay JDK 8/11 toolchains, and dependency caches.
./gradlew testClasses --console=plain
