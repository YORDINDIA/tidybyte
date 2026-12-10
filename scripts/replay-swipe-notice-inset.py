"""Replay PR #10's common swipe host and its subsequent PR #32 notice policy.

Uses git history and a local Swift interpreter. The recorder captures the inset
edge and construction of the notice component, without rendering SwiftUI.
"""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
# Both sides are reachable from main. The squash contains 0c168ad's fixed
# host and modifier blobs; its parent still has the unmodified swipe host.
FIX = "8dffdaf4aa30e38aa4b842c6084121c2ed415113"
HOST = "Features/Swipe/SwipeSessionRoute.swift"
NOTICE = "Shared/Components/RecentlyDeletedNotice.swift"
NAV = "App/AppNavigation.swift"


def source(rev, path):
    if rev:
        return subprocess.check_output(["git", "-C", ROOT, "show", f"{rev}:Tidybyte/{path}"], text=True)
    return (ROOT / "ios/Tidybyte" / path).read_text()


def body(text, declaration):
    return text.split(declaration + " {\n", 1)[1].split("\n    }", 1)[0]


RECORDER = """
struct Session { let showCompletion: Bool }
struct RecentlyDeletedNotice {}
enum Edge { case top, bottom, leading, trailing }
@resultBuilder enum NoticeBuilder {
    static func buildExpression(_ notice: RecentlyDeletedNotice) -> Bool { true }
    static func buildBlock(_ hasNotice: Bool) -> Bool { hasNotice }
    static func buildOptional(_ notice: Bool?) -> Bool { notice ?? false }
}
struct SwipeSessionView {
    let viewModel: Navigation
    var edges: [Edge] = []
    var notices: [Bool] = []
    func safeAreaInset(edge: Edge, @NoticeBuilder content: () -> Bool) -> Self {
        var copy = self
        copy.edges.append(edge)
        copy.notices.append(content())
        return copy
    }
}
"""


def program(rev):
    host = source(rev, HOST).split("struct SwipeSessionHostView:", 1)[1]
    notice, nav = source(rev, NOTICE), source(rev, NAV)
    code = RECORDER + """
struct Navigation {
    let selectedTab: Int
    let activeSwipeSessionTab: Int?
    let activeSwipeSession: Session?
"""
    for flag in ("isShowingSwipeCompletion", "isInSwipeSession"):
        decl = f"var {flag}: Bool"
        if decl in nav:
            code += f"    {decl} {{\n{body(nav, decl)}\n    }}\n"
    code += "}\n"
    modifier = "func recentlyDeletedNoticeInset() -> some View"
    if modifier in notice:
        rendering = body(notice.split("struct RecentlyDeletedNoticeInset:", 1)[1],
                         "func body(content: Content) -> some View")
        code += f"""
struct RecentlyDeletedNoticeInset {{
    func body(content: SwipeSessionView) -> SwipeSessionView {{
        let appNavigation = content.viewModel
        return {rendering.strip()}
    }}
}}
extension SwipeSessionView {{
    func modifier(_ inset: RecentlyDeletedNoticeInset) -> Self {{ inset.body(content: self) }}
    func recentlyDeletedNoticeInset() -> Self {{
{body(notice, modifier)}
    }}
}}
"""
    return code + f"""
struct Host {{
    let viewModel: Navigation
    var body: SwipeSessionView {{
{body(host, "var body: some View")}
    }}
}}
""" + """
for selected in 0..<4 {
    for owner in [nil, 0, 1, 2, 3] as [Int?] {
        for completed in owner == nil ? [false] : [false, true] {
            let session = owner.map { _ in Session(showCompletion: completed) }
            let scene = Navigation(selectedTab: selected, activeSwipeSessionTab: owner, activeSwipeSession: session)
            let result = Host(viewModel: scene).body
            print(result.edges == [.bottom], result.notices == [true])
        }
    }
}
"""


def test_swipe_host_installs_one_bottom_inset_and_obeys_session_policy():
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp, "main.swift")
        for rev in (FIX + "^", FIX, None):
            path.write_text(program(rev))
            rows = subprocess.check_output([os.environ.get("SWIFT_EXEC", "swift"), str(path)], text=True).splitlines()
            expected = []
            for selected in range(4):
                for owner in (None, *range(4)):
                    for completed in ((False,) if owner is None else (False, True)):
                        suppressed = selected == owner and (completed or rev is None)
                        expected.append("true false" if suppressed else "true true")
            if rev == FIX + "^":
                assert rows == ["false false"] * len(expected), "historical host should install no inset"
                assert expected.count("true true") == 32
            else:
                assert rows == expected, (rev or "working tree", list(zip(rows, expected)))
    print("36 scenes per revision: old host misses 32 notices; #10 and the current session policy pass.")


if __name__ == "__main__":
    test_swipe_host_installs_one_bottom_inset_and_obeys_session_policy()
