# Source from android/: sets JDK 21, the SDK and the emulator path for this shell, and writes local.properties once.
if [ -x /usr/libexec/java_home ] && /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
fi
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
case ":$PATH:" in
  *":$ANDROID_HOME/emulator:"*) ;;
  *) export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH" ;;
esac
# BASH_SOURCE in bash, %x (the sourced file) in zsh.
if [ -n "${BASH_SOURCE:-}" ]; then _tb_src="${BASH_SOURCE[0]}"; elif [ -n "${ZSH_VERSION:-}" ]; then _tb_src="${(%):-%x}"; else _tb_src="$0"; fi
_tb_root="$(cd "$(dirname "$_tb_src")/.." && pwd)"
[ -f "$_tb_root/local.properties" ] || printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$_tb_root/local.properties"
unset _tb_src _tb_root
