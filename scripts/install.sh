#!/usr/bin/env bash
# Install the latest release of the sweet native binary on Linux.
# The script downloads the Linux zip of the latest GitHub release, extracts it
# into INSTALL_PATH/sweet-mnm/native and makes a symbolic link INSTALL_PATH/sweet.
# The binary must stay in the same directory as its .so libraries.
#
# Usage: ./scripts/install.sh [--install-path DIR] [-n] [VERSION]
#   --install-path DIR     Optional. The install directory. Default: $HOME/.local/bin
#                          If you do not set it, the script shows the default path and asks for confirmation.
#   -n, --non-interactive  Optional. Do not ask for confirmation.
#   VERSION                Optional. The release tag to install, for example v1.10.0.
#                          Default: the latest release.
# Requires: curl, unzip.

set -euo pipefail

readonly REPO="yagrim/sweet-mnm"
readonly DEFAULT_INSTALL_PATH="$HOME/.local/bin"

# Set by parse_args.
INSTALL_PATH="$DEFAULT_INSTALL_PATH"
INSTALL_PATH_SET=false
NON_INTERACTIVE=false
VERSION=""

die() {
    local line
    for line in "$@"; do
        echo "$line" >&2
    done
    exit 1
}

usage() {
    echo "Usage: install.sh [--install-path DIR] [-n] [VERSION]"
    echo "  --install-path DIR     The install directory. Default: \$HOME/.local/bin"
    echo "                         If you do not set it, the script asks for confirmation."
    echo "  -n, --non-interactive  Do not ask for confirmation."
    echo "  VERSION                The release tag to install, for example v1.10.0. Default: the latest release."
    echo "  -h, --help             Show this help."
}

die_with_usage() {
    echo "Error: $1" >&2
    usage >&2
    exit 1
}

parse_args() {
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --install-path)
                [[ $# -ge 2 && -n "$2" ]] || die "Error: --install-path needs a directory."
                INSTALL_PATH="$2"
                INSTALL_PATH_SET=true
                shift 2
                ;;
            --install-path=*)
                INSTALL_PATH="${1#*=}"
                [[ -n "$INSTALL_PATH" ]] || die "Error: --install-path needs a directory."
                INSTALL_PATH_SET=true
                shift
                ;;
            -n | --non-interactive)
                NON_INTERACTIVE=true
                shift
                ;;
            -h | --help)
                usage
                exit 0
                ;;
            -*)
                die_with_usage "unknown option '$1'."
                ;;
            *)
                [[ -z "$VERSION" ]] || die_with_usage "too many arguments."
                VERSION="$1"
                shift
                ;;
        esac
    done
    readonly INSTALL_PATH INSTALL_PATH_SET NON_INTERACTIVE VERSION
}

# Shows the default install path and asks the user to continue.
# It does not ask if the user set --install-path or --non-interactive.
confirm_install_path() {
    if [[ "$INSTALL_PATH_SET" == true || "$NON_INTERACTIVE" == true ]]; then
        return
    fi
    # Read from the terminal, so that the question also works when the script comes from a pipe.
    if ! { exec 3</dev/tty; } 2>/dev/null; then
        die "Error: cannot ask for confirmation because there is no terminal." \
            "Use --install-path DIR or --non-interactive."
    fi
    local answer
    echo "Sweet will be installed in: $INSTALL_PATH"
    printf "Continue? [Y/n] "
    read -r answer <&3 || answer="n"
    exec 3<&-
    case "$answer" in
        "" | [Yy] | [Yy][Ee][Ss]) ;;
        *) die "Installation stopped. To use a different directory, use --install-path DIR." ;;
    esac
}

check_requirements() {
    local tool
    for tool in curl unzip; do
        command -v "$tool" >/dev/null 2>&1 || die "Error: '$tool' is not installed."
    done
    [[ "$(uname -s)" == "Linux" ]] || die "Error: this script supports only Linux."
}

# Prints the name of the release asset for the CPU architecture of this machine.
asset_name() {
    local machine
    machine="$(uname -m)"
    case "$machine" in
        x86_64 | amd64) echo "linux-X64.zip" ;;
        aarch64 | arm64) echo "linux-ARM64.zip" ;;
        *) die "Error: the CPU architecture '$machine' is not supported." ;;
    esac
}

# Prints the release tag to install: VERSION if it is set, otherwise the latest release.
release_tag() {
    if [[ -n "$VERSION" ]]; then
        echo "$VERSION"
        return
    fi
    # The /releases/latest URL redirects to /releases/tag/<tag>. This does not use the API rate limit.
    local latest_url tag
    latest_url="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest")"
    tag="${latest_url##*/}"
    [[ -n "$tag" && "$tag" != "latest" ]] || die "Error: cannot find the latest release of $REPO."
    echo "$tag"
}

# Downloads the asset of a release into a file.
download_asset() {
    local tag="$1" asset="$2" output="$3"
    local url="https://github.com/$REPO/releases/download/$tag/$asset"
    echo "Downloading Sweet $tag ($asset)..."
    curl -fSL --progress-bar -o "$output" "$url" \
        || die "Error: cannot download $url" "The release possibly has no build for this architecture."
}

# Extracts the zip file into a directory and makes sure that it contains the binary.
extract_asset() {
    local zip_file="$1" target_dir="$2"
    unzip -q "$zip_file" -d "$target_dir"
    [[ -f "$target_dir/sweet" ]] || die "Error: the zip file does not contain the 'sweet' binary."
    chmod +x "$target_dir/sweet"
}

# Replaces the installed files with the extracted files and updates the link.
install_files() {
    local source_dir="$1" app_dir="$2" link="$3"
    mkdir -p "$INSTALL_PATH" "$(dirname "$app_dir")"
    rm -rf "$app_dir"
    mv "$source_dir" "$app_dir"
    ln -sfn "$app_dir/sweet" "$link"
}

print_summary() {
    local tag="$1" app_dir="$2" link="$3"
    echo "Installed Sweet $tag in $app_dir"
    echo "Link: $link"
    "$link" version || true
    case ":$PATH:" in
        *":$INSTALL_PATH:"*) ;;
        *) echo "Note: $INSTALL_PATH is not in your PATH. Add it to run 'sweet' from any directory." ;;
    esac
}

main() {
    parse_args "$@"
    check_requirements
    confirm_install_path

    local asset tag work_dir
    local app_dir="$INSTALL_PATH/sweet-mnm/native"
    local link="$INSTALL_PATH/sweet"
    asset="$(asset_name)"
    tag="$(release_tag)"

    work_dir="$(mktemp -d)"
    # shellcheck disable=SC2064 # Expand work_dir now: it is a local variable.
    trap "rm -rf '$work_dir'" EXIT

    download_asset "$tag" "$asset" "$work_dir/$asset"
    extract_asset "$work_dir/$asset" "$work_dir/extracted"
    install_files "$work_dir/extracted" "$app_dir" "$link"
    print_summary "$tag" "$app_dir" "$link"
}

main "$@"
