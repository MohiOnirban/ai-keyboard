import CoreGraphics

@main
struct OrderedKeyTapsChecks {
  static func main() {
    let taps = OrderedKeyTaps()
    var text = ""
    let t = taps.begin(at: 1)
    let ambiguous = taps.begin(at: 1.03)
    taps.finish(ambiguous) { text.append(text == "t" ? "h" : "g") }
    precondition(text.isEmpty)
    taps.finish(t) { text.append("t") }
    precondition(text == "th")

    // UIKit can report fingers to different views in a different callback order.
    let next = taps.begin(at: 2.02)
    let backspace = taps.begin(at: 2)
    taps.finish(next) { text.append("o") }
    taps.finish(backspace) { text.removeLast() }
    precondition(text == "to")

    let cancelled = taps.begin(at: 3)
    let space = taps.begin(at: 3.02)
    let following = taps.begin(at: 3.04)
    taps.finish(following) { text.append("a") }
    taps.finish(space) { text.append(" ") }
    precondition(text == "to")
    taps.finish(cancelled)
    precondition(text == "to a")

    let unreleased = taps.begin(at: 3.5)
    let released = taps.begin(at: 3.51)
    taps.finish(released) { text.append("n") }
    taps.finishBeforeLayoutChange()
    taps.finish(unreleased) { preconditionFailure("Old-layout tap ran after replacement") }
    precondition(text == "to an")

    let oldDocument = taps.begin(at: 4)
    let stale = taps.begin(at: 4.01)
    taps.finish(stale) { preconditionFailure("Retired document received a tap") }
    taps.reset()
    taps.finish(oldDocument) { preconditionFailure("Cancelled tap ran after reset") }
    let current = taps.begin(at: 5)
    taps.finish(current) { text.append("b") }
    precondition(text == "to anb")
    let slot = CGRect(x: 0, y: 0, width: 40, height: 56)
    var release = LetterReleaseRegion(slot: slot, touchDown: CGPoint(x: 6, y: 28))
    var recorded = "y"
    let o = taps.begin(at: 6)
    let u = taps.begin(at: 6.04)
    taps.finish(u) { recorded.append("u") }
    release.record(CGPoint(x: 0, y: 28))
    release.record(CGPoint(x: -20, y: 28))
    precondition(o.overlapped && u.overlapped)
    precondition(!release.accepts(rollover: false) && release.accepts(rollover: o.overlapped))
    precondition(recorded == "y")
    taps.finish(o) { recorded.append("o") }
    precondition(recorded == "you")

    release.record(CGPoint(x: -24, y: 28))
    release.record(CGPoint(x: 5, y: 28))
    precondition(!release.accepts(rollover: true))

    var edge = LetterReleaseRegion(slot: slot, touchDown: CGPoint(x: 2, y: 28))
    edge.record(CGPoint(x: -20, y: 28))
    precondition(!edge.accepts(rollover: true))
    print("Ordered iOS key taps and release geometry passed")
  }
}
