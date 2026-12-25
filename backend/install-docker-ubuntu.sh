#!/usr/bin/env bash
set -euo pipefail

usage() {
    printf 'Usage: sudo %s [--help]\n' "$0"
    printf '%s\n' 'Install Docker Engine, Buildx and Compose from the Docker APT repository on Ubuntu.'
}

fail() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

if [[ ${1:-} == --help || ${1:-} == -h ]]; then
    usage
    exit 0
fi
if (( $# != 0 )); then
    usage >&2
    exit 2
fi

(( EUID == 0 )) || fail 'Run this installer with sudo on the target Ubuntu host.'
[[ -r /etc/os-release ]] || fail 'Cannot identify the host operating system.'
# shellcheck source=/dev/null
source /etc/os-release
[[ ${ID:-} == ubuntu ]] || fail 'This installer supports Ubuntu only.'
command -v systemctl >/dev/null && [[ -d /run/systemd/system ]] ||
    fail 'The target Ubuntu host must be running systemd.'

docker_repository_exists() {
    local source_file
    for source_file in /etc/apt/sources.list /etc/apt/sources.list.d/*.list /etc/apt/sources.list.d/*.sources; do
        if [[ -f $source_file ]] &&
            grep -Eq '^[[:space:]]*(deb[[:space:]]|URIs:).*https://download\.docker\.com/linux/ubuntu([[:space:]/]|$)' "$source_file"; then
            return 0
        fi
    done
    return 1
}

install_docker_repository() (
    local codename=${UBUNTU_CODENAME:-${VERSION_CODENAME:-}}
    [[ $codename =~ ^[a-z][a-z0-9]*$ ]] || fail 'Cannot determine the Ubuntu release codename.'

    local keyring=/etc/apt/keyrings/chainnews-docker.asc
    local source_file=/etc/apt/sources.list.d/chainnews-docker.sources
    [[ ! -e $source_file && ! -L $source_file ]] ||
        fail "Review the existing APT configuration at $source_file."

    apt-get update
    apt-get install -y --no-remove --no-install-recommends ca-certificates curl
    mkdir -p /etc/apt/keyrings /etc/apt/sources.list.d

    local key_tmp='' source_tmp=''
    trap 'rm -f -- "${key_tmp:-}" "${source_tmp:-}"' EXIT
    if [[ ! -e $keyring && ! -L $keyring ]]; then
        key_tmp=$(mktemp /etc/apt/keyrings/.chainnews-docker.XXXXXX)
        curl --fail --silent --show-error --location --proto '=https' --retry 3 \
            https://download.docker.com/linux/ubuntu/gpg --output "$key_tmp"
        chmod 0644 "$key_tmp"
        ln -T -- "$key_tmp" "$keyring"
    fi

    source_tmp=$(mktemp /etc/apt/sources.list.d/.chainnews-docker.XXXXXX)
    cat > "$source_tmp" <<EOF
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: $codename
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: $keyring
EOF
    chmod 0644 "$source_tmp"
    ln -T -- "$source_tmp" "$source_file"
)

if command -v dockerd >/dev/null && command -v docker >/dev/null &&
    docker compose version >/dev/null 2>&1 && docker buildx version >/dev/null 2>&1; then
    printf '%s\n' 'Docker Engine, Compose and Buildx are already installed.'
else
    if ! docker_repository_exists; then
        install_docker_repository
    fi
    apt-get update
    if ! apt-get install -y --no-remove --no-install-recommends \
        docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin; then
        fail 'Docker installation failed. Check the APT output for package conflicts.'
    fi
fi

systemctl enable --now docker.service
systemctl is-active --quiet docker.service
env -u DOCKER_HOST -u DOCKER_CONTEXT docker --host unix:///var/run/docker.sock version --format 'Docker Engine {{.Server.Version}}'
docker compose version
docker buildx version
