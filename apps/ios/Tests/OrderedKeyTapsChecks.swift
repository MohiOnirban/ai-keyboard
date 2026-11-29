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
    precondition(!release.accepts(after: 0.25) && release.accepts(after: 0.25, overlapping: o.overlapped))
    precondition(recorded == "y")
    taps.finish(o) { recorded.append("o") }
    precondition(recorded == "you")

    release.record(CGPoint(x: -24, y: 28))
    release.record(CGPoint(x: 5, y: 28))
    precondition(!release.accepts(after: 0.25, overlapping: true))

    var edge = LetterReleaseRegion(slot: slot, touchDown: CGPoint(x: 2, y: 28))
    edge.record(CGPoint(x: -20, y: 28))
    precondition(!edge.accepts(after: 0.09, overlapping: true))
    var besideShift = LetterReleaseRegion(slot: slot, touchDown: CGPoint(x: 12, y: 28), leftLetter: false)
    besideShift.record(CGPoint(x: -20, y: 28))
    precondition(!besideShift.accepts(after: 0.09))

    // Actual marker coordinates from the late failing Y/O/U sequence in the recording.
    let centers = [316.0, 487.0, 373.0]
    let paths = [[CGPoint(x: 326.1, y: 942.3), CGPoint(x: 330.9, y: 941.7), CGPoint(x: 352.7, y: 940.0)],
      [CGPoint(x: 472.8, y: 910.7), CGPoint(x: 442.7, y: 921.4), CGPoint(x: 423.5, y: 924.7)],
      [CGPoint(x: 374.3, y: 946.8), CGPoint(x: 374.3, y: 946.8)]]
    for elapsed in [0.04, 0.07, 0.11, 0.16] {
      for (cx, path) in zip(centers, paths) {
        let key = CGRect(x: cx - 28.5, y: 880, width: 57, height: 81)
        var region = LetterReleaseRegion(slot: key, touchDown: path[0])
        for sample in path {
          region.record(sample)
          precondition(!region.startsGlide(at: sample, after: elapsed))
        }
        precondition(region.accepts(after: elapsed))
      }
    }
    // Deliberate slow adjacent and fast multi-key strokes still leave the tap region.
    for (elapsed, x) in [(0.25, -17.0), (0.07, -60.0)] {
      var swipe = LetterReleaseRegion(slot: slot, touchDown: CGPoint(x: 20, y: 28))
      let end = CGPoint(x: x, y: 28)
      swipe.record(end)
      precondition(!swipe.accepts(after: elapsed) && swipe.startsGlide(at: end, after: elapsed))
    }
    print("Ordered iOS key taps and release geometry passed")
  }
}
