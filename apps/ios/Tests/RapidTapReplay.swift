import Foundation

// Replays letter release and commit ordering without a host editor or autocorrection.
@main
enum RapidTapReplay {
  static func main() {
    let recordedCenters = [316.0, 487.0, 373.0]
    var centers: [Character: CGPoint] = [:]
    for (row, letters) in ["qwertyuiop", "asdfghjkl", "zxcvbnm"].enumerated() {
      for (column, letter) in letters.enumerated() {
        let inset = Double(10 - letters.count) / 2
        centers[letter] = CGPoint(x: 31 + 57 * (Double(column) + inset), y: 920.5 + 81 * Double(row))
      }
    }
    // Three measured bursts and a stationary control, in the recording's pixels.
    let traces: [[[(Double, Double)]]] = [
      [[(326, 942), (331, 942), (353, 940)], [(473, 911), (443, 921), (424, 925)], [(374, 947)]],
      [[(323, 947), (364, 941), (381, 939)], [(466, 926), (422, 936), (417, 937)], [(389, 934)]],
      [[(295, 940)], [(503, 946), (494, 946), (465, 944)], [(378, 945)]],
      [[(316, 921)], [(487, 921)], [(373, 921)]],
    ]
    var trials = 0, mismatches = 0, lostLetters = 0
    for trace in traces {
      for spacing in [0.020, 0.035, 0.055, 0.080, 0.110, 0.160] {
        for hold in [0.045, 0.075, 0.110, 0.160] {
          for word in ["you", "yuu", "gym", "the", "gig", "wow", "run", "did"] {
            let taps = OrderedKeyTaps()
            var tokens: [Int: OrderedKeyTaps.Token] = [:]
            var events: [(time: Double, index: Int, isDown: Bool)] = []
            for i in 0..<3 {
              let down = Double(i) * spacing
              events.append((down, i, true))
              // The second thumb may lift before the first.
              events.append((down + hold * (i == 1 ? 0.5 : 1), i, false))
            }
            let letters = Array(word)
            var result = ""
            for event in events.sorted(by: { $0.time == $1.time ? $0.isDown && !$1.isDown : $0.time < $1.time }) {
              let i = event.index
              if event.isDown {
                tokens[i] = taps.begin(at: event.time)
              } else {
                let center = centers[letters[i]]!
                let slot = CGRect(x: center.x - 28.5, y: center.y - 40.5, width: 57, height: 81)
                let path = trace[i].map {
                  CGPoint(x: center.x + $0.0 - recordedCenters[i], y: center.y + $0.1 - 920.5)
                }
                var region = LetterReleaseRegion(slot: slot, touchDown: path[0])
                for point in path { region.record(point) }
                let token = tokens[i]!
                let elapsed = event.time - Double(i) * spacing
                let accepts = region.accepts(after: elapsed, overlapping: token.overlapped)
                taps.finish(token) { if accepts { result.append(letters[i]) } }
              }
            }
            trials += 1
            if result != word { mismatches += 1 }
            lostLetters += word.count - result.count
          }
        }
      }
    }
    print("iOS release/queue replay: \(trials) sequences, \(mismatches) mismatches, \(lostLetters) missing letters")
    if mismatches != 0 { exit(1) }
  }
}
