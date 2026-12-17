#!/usr/bin/env bash
set -euo pipefail

# Initialize the styleguide submodule (required by skills_lint.py).
git submodule update --init --recursive

# Ensure Python 3.14 is available for .claude/skills/*/scripts/*.py and on PATH in non-interactive shells.
sed -i '/case \$- in/,/esac/d' "$HOME/.bashrc" 2>/dev/null || true
export PATH="$HOME/.local/bin:$PATH"
if ! command -v python3.14 >/dev/null 2>&1 && command -v uv >/dev/null 2>&1; then
  uv python install 3.14
fi
grep -qxF 'export PATH="$HOME/.local/bin:$PATH"' "$HOME/.bashrc" 2>/dev/null ||
  echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$HOME/.bashrc"

# Route Maven Central through Google's GCS mirror when reachable to avoid HTTP 429 rate limits on shared cloud IPs.
mirror_init="$HOME/.gradle/init.d/maven-central-mirror.gradle"
if [ ! -f "$mirror_init" ] &&
  curl -fsSI --max-time 5 https://maven-central.storage-download.googleapis.com/maven2/org/slf4j/slf4j-api/maven-metadata.xml >/dev/null 2>&1; then
  mkdir -p "$HOME/.gradle/init.d"
  cat > "$mirror_init" <<'EOF'
def gcsMirror = 'https://maven-central.storage-download.googleapis.com/maven2'

gradle.beforeSettings { settings ->
    settings.pluginManagement.repositories {
        maven {
            name = 'GoogleMavenCentralMirror'
            url = uri(gcsMirror)
        }
        gradlePluginPortal()
    }
}

gradle.allprojects {
    [buildscript.repositories, repositories].each { repos ->
        repos.all { repo ->
            if (repo instanceof MavenArtifactRepository) {
                def u = repo.url.toString()
                if (u.startsWith('https://repo.maven.apache.org/maven2') || u.startsWith('https://repo1.maven.org/maven2')) {
                    repo.url = uri(gcsMirror)
                }
            }
        }
    }
}
EOF
fi

# Warm the Gradle wrapper, foojay-provisioned JDK 8/11 toolchains, and dependency caches.
./gradlew testClasses --console=plain
