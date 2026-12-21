// SPDX-License-Identifier: GPL-2.0-or-later
// ZC Droid: Husk's HuskLog.swift copied with the log files renamed to zcdroid.log /
// zcdroid-native.log, the build-stamp keys renamed, and an NSLog [ZCDroid] marker added.
// Behaviour is otherwise Husk's: stdio is captured to a file, mirrored here, and crash
// handlers label the last line. husk_ios_jit_log_footprint comes from src/ios-jit.
import Foundation
import Darwin
import UIKit
import os

/// Everything Husk knows, in one chronological file.
///
/// The problem this solves: QEMU and Husk's own C code write diagnostics with
/// `fprintf(stderr, ...)`, and on iOS stderr goes nowhere a user can reach. So
/// before anything else runs, stdout and stderr are redirected into a pipe that a
/// reader thread drains, writing every line to three places at once:
///
///   * `Documents/zcdroid.log`, retrievable over the Files app or the share sheet
///   * `os_log`, so Console.app shows it live with the device attached
///   * an in-memory ring buffer the app can display without leaving the device
///
/// Because QEMU's output and Husk's Swift logging both land in the same stream,
/// the ordering between "the JIT region was allocated" and "QEMU started
/// translating" is preserved, which is exactly the ordering that matters when
/// something goes wrong.
enum HuskLog {
    private static let osLog = Logger(subsystem: "com.jonny.zcdroid", category: "zcdroid")

    /// Exposed because a C signal handler closure cannot capture context.
    fileprivate static var rawLogFD: Int32 { logFD }
    /// The bridge mirror's fd, for the crash handler's last writes.
    fileprivate static var rawMirrorFD: Int32 { mirrorFDs.first ?? -1 }
    private static var logFD: Int32 = -1
    /// Death marker (1.0.11): a tiny fsync'd file beside the log recording
    /// how the previous run ended. "running" while alive, "clean" on an
    /// orderly exit, "crash signal=N" written by the signal handler. A
    /// marker still saying "running" at the next boot means the process
    /// died without any handler running -- SIGKILL (jetsam, watchdog, host
    /// kill) -- which is otherwise indistinguishable from a truncated log.
    /// The fd stays open so the handler can write it async-signal-safely.
    fileprivate static var rawMarkerFD: Int32 { markerFD }
    private static var markerFD: Int32 = -1
    private static var previousMarker = ""
    private static var heartbeatCount = 0
    static var deathMarkerURL: URL {
        logFileURL.deletingLastPathComponent().appendingPathComponent("zcdroid-death-marker.txt")
    }
    /// Mirror copies of the log at findable paths. The primary log sits in
    /// this guest's Documents, whose container folder is a random UUID from
    /// ZC's file browser — nobody can find it. The ZCModules/ZCDroid bridge
    /// folder is the path ZC itself uses for launch.json, so a copy under
    /// its Logs/ is where a human (or ZC) looks first; Documents/Logs/
    /// mirrors the host's own log layout. Same lines, same synchronous
    /// writes; the original Documents/zcdroid.log stays authoritative.
    private static var mirrorFDs: [Int32] = []
    private static var mirrorURLs: [URL] = []

    static var mirrorLogURLs: [URL] {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        var urls = [docs.appendingPathComponent("ZCModules/ZCDroid/Logs/zcdroid.log")]
        // The host's own Logs folder (ZC's Documents/Logs, where ZCSS.log
        // lives) — NOT this guest's Documents/Logs, which is what a plain
        // relative "Logs/" resolved to and nobody ever saw. From the
        // guest's view its Documents is
        // <host>/Documents/Data/Application/<uuid>/Documents, so the host
        // Documents is three levels up; LC_HOME_PATH (the host home LC
        // exports to guests) says the same thing directly when present.
        if let home = ProcessInfo.processInfo.environment["LC_HOME_PATH"], !home.isEmpty {
            urls.append(URL(fileURLWithPath: home).appendingPathComponent("Documents/Logs/zcdroid.log"))
        }
        let hostDocs = docs.deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        if hostDocs.lastPathComponent == "Documents" {
            urls.append(hostDocs.appendingPathComponent("Logs/zcdroid.log"))
        }
        return urls
    }
    fileprivate static var pipeReadFD: Int32 = -1

    /// Scratch space for the crash handler, taken before it is needed.
    /// Nothing inside a signal handler may allocate.
    fileprivate static let crashBuf =
        UnsafeMutableRawPointer.allocate(byteCount: 8192, alignment: 16)

    /// Frame pointers for the crash backtrace, taken before they are needed.
    fileprivate static let crashFrames =
        UnsafeMutablePointer<UnsafeMutableRawPointer?>.allocate(capacity: 64)
    private static var pipeWriteFD: Int32 = -1
    private static var started = false
    private static let writeLock = NSLock()
    private static let startTime = Date()

    /// Recent lines, for the in-app viewer. Bounded so a long session cannot grow
    /// without limit.
    private static let ringLimit = 4000
    private static var ring: [String] = []
    private static let ringLock = NSLock()

    static var logFileURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("zcdroid.log")
    }

    /// Per-file size cap. A runaway retry loop once grew these logs past
    /// 100 MB each; every log (main, mirrors, native) rotates at this size
    /// and consecutive duplicate lines collapse into a repeat count.
    static let logCapBytes = 4 * 1024 * 1024
    private static var bytesWritten = 0
    private static var lastDedupeKey = ""
    private static var repeatCount = 0

    static func recentLines(_ n: Int = 400) -> [String] {
        ringLock.lock(); defer { ringLock.unlock() }
        return Array(ring.suffix(n))
    }

    /// One startup-stage line on the shared boot clock (1.0.29): native
    /// stages log the same format, so a single log shows where the
    /// black-screen time went, segment by segment.
    static func bootStage(_ stage: String) {
        log("boot", "stage=\(stage) t=\(tl_boot_elapsed_ms())ms")
    }

    // MARK: - Startup

    static func start() {
        guard !started else { return }
        started = true

        // A write to a pipe whose read end has closed raises SIGPIPE, and the
        // default action for SIGPIPE is to terminate the process. Since stdout and
        // stderr are about to become that pipe, ignore it outright -- a logging
        // failure must never be able to kill the app it is trying to diagnose.
        signal(SIGPIPE, SIG_IGN)

        // Fresh file each launch. StikDebug relaunches us after attaching, so the
        // run that matters is always the most recent one; keeping the previous
        // run's noise would make the log harder to read, not easier.
        // ...but the previous run is kept as zcdroid-prev.log, because when a game took Husk down with it, that run's log is
        // the crash report (CrashReport.swift).
        let url = logFileURL
        let prev = url.deletingLastPathComponent().appendingPathComponent("zcdroid-prev.log")
        try? FileManager.default.removeItem(at: prev)
        try? FileManager.default.moveItem(at: url, to: prev)
        capFileTail(prev)
        logFD = open(url.path, O_CREAT | O_WRONLY | O_TRUNC, 0o644)

        // Open the mirrors with the same rotation: previous run kept beside
        // each copy as zcdroid-prev.log.
        for mirror in mirrorLogURLs {
            let dir = mirror.deletingLastPathComponent()
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let mprev = dir.appendingPathComponent("zcdroid-prev.log")
            try? FileManager.default.removeItem(at: mprev)
            try? FileManager.default.moveItem(at: mirror, to: mprev)
            capFileTail(mprev)
            let fd = open(mirror.path, O_CREAT | O_WRONLY | O_TRUNC, 0o644)
            // Keep the URL beside its fd: a mirror that cannot open (host
            // Logs outside the guest's reach) must not shift the pairing
            // rotation relies on.
            if fd >= 0 { mirrorFDs.append(fd); mirrorURLs.append(mirror) }
        }

        // Death marker: read how the last run ended before overwriting it.
        previousMarker = (try? String(contentsOf: deathMarkerURL, encoding: .utf8))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        markerFD = open(deathMarkerURL.path, O_CREAT | O_RDWR, 0o644)
        writeMarker("running pid=\(ProcessInfo.processInfo.processIdentifier)")

        redirectStdio()
        installCrashHandlers()
        logBanner()
        if previousMarker.isEmpty {
            log("boot", "previous run: no death marker (first run with markers, or marker lost)")
        } else if previousMarker.hasPrefix("clean") {
            log("boot", "previous run ended cleanly (\(previousMarker))")
        } else if previousMarker.hasPrefix("fatal") || previousMarker.hasPrefix("crash") {
            log("boot", "previous run crashed (\(previousMarker)); see zcdroid-prev.log tail")
        } else {
            log("boot", "previous run died WITHOUT a crash handler (\(previousMarker)) -- SIGKILL: jetsam, watchdog, or host kill; last heartbeat in zcdroid-prev.log bounds the time and footprint")
        }
        NotificationCenter.default.addObserver(forName: UIApplication.willTerminateNotification, object: nil, queue: nil) { _ in
            HuskLog.markCleanExit("willTerminate")
            // Termination must not wait on atexit handlers or static
            // destructors: a wedged guest (blocked swap, stuck native) gets
            // no chance to hold the process open past the host's close.
            Darwin._exit(0)
        }
        replayPreviousNativeLog()
    }

    /// Overwrite the death marker and fsync it. Fixed-width write so a
    /// shorter new state never leaves tail bytes of the old one.
    private static func writeMarker(_ text: String) {
        guard markerFD >= 0 else { return }
        var padded = text
        while padded.count < 128 { padded += " " }
        padded.withCString { p in
            _ = lseek(markerFD, 0, SEEK_SET)
            _ = write(markerFD, p, 128)
            _ = fsync(markerFD)
        }
    }

    /// Flush core-buffered guest data before the process goes
    /// (1.0.41): SharedPreferences apply() writes still queued
    /// and a sync(), so the host's staging writeback -- which
    /// retires the container copy into Android/data and
    /// Android/Shared Storage when the core stops -- copies
    /// complete data. Every deliberate _exit passes through
    /// markCleanExit/markFatalExit, so the flush lives here
    /// rather than at each exit site. Bounded at 2.5 s: a
    /// wedged guest (the unload-timeout and stuck-engine exits
    /// are exactly that case) must not hold the exit open; the
    /// native flush waits 2 s internally and the semaphore
    /// covers a DVM entry blocked by stuck guest code.
    private static func flushGuestDataForExit(_ why: String) {
        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global(qos: .userInitiated).async {
            husk_native_flush_for_exit()
            done.signal()
        }
        if done.wait(timeout: .now() + 2.5) == .timedOut {
            log("boot", "flush for exit (\(why)) timed out at 2.5s; exiting anyway")
        }
    }

    /// Record an orderly exit so the next boot does not report a phantom
    /// SIGKILL. Called before deliberate exit(0) paths and on willTerminate.
    static func markCleanExit(_ why: String) {
        flushGuestDataForExit(why)
        log("boot", "clean exit (\(why))")
        flushNow()
        writeMarker("clean \(why)")
    }

    /// Record an unrecoverable app crash (the Java main thread died on an
    /// uncaught exception, or a native fatal): the marker's "fatal" prefix
    /// is the host's signal to stop relaunching this app instead of
    /// loop-restarting a crasher. The caller exits right after.
    static func markFatalExit(_ why: String) {
        flushGuestDataForExit(why)
        log("boot", "fatal exit (\(why))")
        flushNow()
        writeMarker("fatal \(why)")
    }

    /// Heartbeat (1.0.11): one fsync'd line every ~2 s with uptime, engine
    /// frames, and resident memory. When a run dies with no handler line,
    /// the last heartbeat bounds when it died and how large it had grown --
    /// the difference between jetsam (footprint climbing to the limit) and
    /// a watchdog/host kill (footprint flat). Written raw, bypassing the
    /// dedupe path, and fsync'd so it survives SIGKILL.
    static func heartbeat(frames: UInt) {
        heartbeatCount += 1
        guard heartbeatCount % 2 == 0 else { return }
        var info = mach_task_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout<mach_task_basic_info>.size / MemoryLayout<integer_t>.size)
        let kr = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
            }
        }
        let residentMiB = kr == KERN_SUCCESS ? Int(info.resident_size / (1024 * 1024)) : -1
        let uptime = Int(Date().timeIntervalSince(startTime))
        writeLock.lock()
        writeRawLocked("[hb] uptime=\(uptime)s frames=\(frames) resident=\(residentMiB)MiB")
        if logFD >= 0 { fsync(logFD) }
        for fd in mirrorFDs where fd >= 0 { fsync(fd) }
        writeLock.unlock()
    }

    /// Put the last run's native output into this run's log.
    ///
    /// When QEMU aborts, its reason lands in zcdroid-native.log and the process is
    /// gone before anything mirrors it -- and that file was not in the share
    /// sheet either, so the one artefact explaining a crash was the one nobody
    /// could retrieve. Replaying it here puts it in zcdroid.log, which is the file
    /// people already know how to send.
    private static func replayPreviousNativeLog() {
        guard let data = try? Data(contentsOf: previousNativeLogURL),
              !data.isEmpty,
              let text = String(data: data.suffix(8 * 1024), encoding: .utf8)
        else { return }

        // A Go runtime panic (MarcoTV-class apps) prints its reason hundreds of
        // lines above the goroutine dump's tail; pull those lines out first so
        // the crash cause is in the log Jonny sends, not cut off.
        if let big = try? Data(contentsOf: previousNativeLogURL),
           let bigText = String(data: big.suffix(512 * 1024), encoding: .utf8) {
            let needles = ["panic:", "fatal error:", "unexpected signal", "SIGSEGV", "SIGABRT", "runtime error:", "throwing", "Abort trap"]
            var shown = 0
            for line in bigText.split(separator: "\n", omittingEmptySubsequences: true) where shown < 8 {
                if needles.contains(where: { line.contains($0) }) {
                    log("prev", "crash line: \(line.prefix(300))")
                    shown += 1
                }
            }
        }
        let lines = text.split(separator: "\n", omittingEmptySubsequences: true).suffix(40)
        guard !lines.isEmpty else { return }
        log("prev", "---- last \(lines.count) lines from the previous run "
                  + "(the one that may have crashed) ----")
        for line in lines { log("prev", String(line)) }
        log("prev", "---- end of the previous run ----")
    }

    /// QEMU's own stderr, this run and the one before it.
    static var nativeLogURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("zcdroid-native.log")
    }
    static var previousNativeLogURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("zcdroid-native-prev.log")
    }

    /// Force everything out to disk.
    static func flushNow() {
        if logFD >= 0 { fsync(logFD) }
        for fd in mirrorFDs where fd >= 0 { fsync(fd) }
    }

    /// Trim an oversized rotated file to its last megabyte (the tail is
    /// where the crash context lives). Pre-cap versions left 100 MB+
    /// prev files behind; this shrinks them at the next launch.
    private static func capFileTail(_ url: URL, keep: Int = 1024 * 1024) {
        guard let size = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? Int,
              size > logCapBytes,
              let handle = try? FileHandle(forReadingFrom: url) else { return }
        defer { try? handle.close() }
        try? handle.seek(toOffset: UInt64(size - keep))
        guard let tail = try? handle.readToEnd(), !tail.isEmpty else { return }
        try? tail.write(to: url)
    }

    /// Rotate main + mirrors when the cap is hit: current becomes prev,
    /// fresh files start with a rotation note. Caller holds writeLock.
    private static func rotateLogsLocked() {
        func rotate(_ url: URL, _ fd: Int32) -> Int32 {
            if fd >= 0 { close(fd) }
            let prev = url.deletingLastPathComponent().appendingPathComponent("zcdroid-prev.log")
            try? FileManager.default.removeItem(at: prev)
            try? FileManager.default.moveItem(at: url, to: prev)
            return open(url.path, O_CREAT | O_WRONLY | O_TRUNC, 0o644)
        }
        logFD = rotate(logFileURL, logFD)
        mirrorFDs = zip(mirrorURLs, mirrorFDs).map { rotate($0.0, $0.1) }
        bytesWritten = 0
        lastDedupeKey = ""
        repeatCount = 0
        writeRawLocked("[log] rotated at \(logCapBytes / (1024 * 1024)) MB cap; previous segment in zcdroid-prev.log")
    }

    /// Write one already-formatted line to every log fd. Caller holds writeLock.
    private static func writeRawLocked(_ line: String) {
        guard let data = (line + "\n").data(using: .utf8) else { return }
        data.withUnsafeBytes { raw in
            for fd in [logFD] + mirrorFDs where fd >= 0 {
                var off = 0
                while off < raw.count {
                    let n = write(fd, raw.baseAddress!.advanced(by: off), raw.count - off)
                    if n <= 0 { break }
                    off += n
                }
            }
        }
        bytesWritten += data.count
    }

    /// Dedupe key: the line without its "[…ms][category] " prefix, so a
    /// retry loop printing the same message with fresh timestamps still
    /// collapses.
    private static func dedupeKey(_ line: String) -> String {
        if line.hasPrefix("["), let close = line.range(of: "] "),
           line[..<close.lowerBound].contains("ms][") {
            return String(line[close.upperBound...])
        }
        return line
    }

    /// Point stdout and stderr at a pipe we drain ourselves.
    ///
    /// Uses raw pipe(2) descriptors held in statics rather than Foundation's Pipe.
    /// Pipe owns its FileHandles and closes their descriptors when it deallocates,
    /// so a locally-scoped Pipe tears down the read end the moment this function
    /// returns -- after which every write to stderr hits a reader-less pipe. These
    /// descriptors belong to no object and are never closed.
    /// A file, not a pipe.
    ///
    /// A pipe loses everything in it when the process dies: QEMU writes an
    /// assertion message, aborts before the reader thread is scheduled, and the
    /// log shows a fatal signal with nothing before it. A file cannot lose
    /// anything -- stderr is unbuffered, so every byte is on disk as it is
    /// written, whatever happens next.
    ///
    /// The previous run's copy is kept rather than overwritten, because the run
    /// that crashed is exactly the one worth reading, and it is replayed into
    /// the next run's zcdroid.log by replayPreviousNativeLog().
    private static func redirectStdio() {
        let dir = FileManager.default.urls(for: .documentDirectory,
                                           in: .userDomainMask)[0]
        let cURL = dir.appendingPathComponent("zcdroid-native.log")
        let prevURL = dir.appendingPathComponent("zcdroid-native-prev.log")
        try? FileManager.default.removeItem(at: prevURL)
        try? FileManager.default.moveItem(at: cURL, to: prevURL)
        capFileTail(prevURL)

        pipeWriteFD = open(cURL.path, O_CREAT | O_WRONLY | O_TRUNC, 0o644)
        pipeReadFD = open(cURL.path, O_RDONLY)
        guard pipeWriteFD >= 0, pipeReadFD >= 0 else {
            log("boot", "WARNING: could not open zcdroid-native.log (errno \(errno)); "
                      + "C-side stderr will not be captured")
            return
        }
        log("boot", "native stderr -> zcdroid-native.log (mirrored here)")

        setvbuf(stdout, nil, _IOLBF, 0)
        setvbuf(stderr, nil, _IONBF, 0)
        dup2(pipeWriteFD, STDOUT_FILENO)
        dup2(pipeWriteFD, STDERR_FILENO)

        let t = Thread {
            var pending = Data()
            var buf = [UInt8](repeating: 0, count: 16 * 1024)
            var sinceCapCheck = 0
            while true {
                // Cap the native file too: stdout/stderr share pipeWriteFD's
                // offset, so truncating and reseeking both fds restarts the
                // file in place. A few bytes written mid-truncate may be
                // lost; the mirrored zcdroid.log keeps the deduped record.
                sinceCapCheck += 1
                if sinceCapCheck >= 25 {   // ~1 s of tail polls
                    sinceCapCheck = 0
                    var st = stat()
                    if fstat(pipeWriteFD, &st) == 0, st.st_size > off_t(logCapBytes) {
                        ftruncate(pipeWriteFD, 0)
                        lseek(pipeWriteFD, 0, SEEK_SET)
                        lseek(pipeReadFD, 0, SEEK_SET)
                        pending.removeAll()
                        emit("[log] zcdroid-native.log truncated at \(logCapBytes / (1024 * 1024)) MB cap", fromStream: false)
                    }
                }
                let n = read(pipeReadFD, &buf, buf.count)
                if n < 0 {
                    if errno == EINTR { continue }
                    break
                }
                // End of file, not end of stream: the writer is still open and
                // more will arrive. A pipe blocked here; a file returns 0, so
                // this is where the tail waits.
                if n == 0 {
                    usleep(40_000)
                    continue
                }
                pending.append(contentsOf: buf[0..<n])

                // Emit complete lines only, so a partial write never splits a
                // message across two log entries.
                while let nl = pending.firstIndex(of: 0x0A) {
                    let lineData = pending.subdata(in: pending.startIndex..<nl)
                    pending.removeSubrange(pending.startIndex...nl)
                    if let line = String(data: lineData, encoding: .utf8) {
                        emit(line, fromStream: true)
                    }
                }
            }
        }
        t.name = "com.zcdroid.log.reader"
        t.qualityOfService = .userInitiated
        t.start()
    }

    /// Turn "the app vanished with no crash log" into a labelled last line.
    ///
    /// Deliberately does NOT touch SIGTRAP: it belongs to the JIT trap
    /// guard in husk-ios-jit.c, which needs to step over an unserviced brk rather
    /// than treat it as fatal. Stealing it here would break JIT detection.
    /// SIGBUS is handled here but installed first (1.0.44): the trap guard
    /// chains to it after logging, so a protection fault (Darwin's SIGBUS)
    /// leaves the same FATAL line and death marker as a segfault instead
    /// of dying silent.
    /// SIGPIPE is already set to SIG_IGN in start() and must stay that way.
    private static func installCrashHandlers() {
        let fatal: [Int32] = [SIGSEGV, SIGABRT, SIGILL, SIGFPE, SIGSYS, SIGBUS]
        for sig in fatal {
            signal(sig) { received in
                // Async-signal-safe only: write(2) straight to the fds, no
                // allocation, no locks, no Swift runtime.
                let msg = "\n*** FATAL SIGNAL \(received) -- process is dying ***\n"
                msg.withCString { p in
                    let n = strlen(p)
                    if HuskLog.rawLogFD >= 0 { _ = write(HuskLog.rawLogFD, p, n) }
                    if HuskLog.rawMirrorFD >= 0 { _ = write(HuskLog.rawMirrorFD, p, n) }
                }
                // Death marker: fsync'd, so the next boot can tell a handled
                // crash from a SIGKILL even if the log tail is lost.
                if HuskLog.rawMarkerFD >= 0 {
                    let marker = "fatal crash signal=\(received)"
                    marker.withCString { p in
                        _ = lseek(HuskLog.rawMarkerFD, 0, SEEK_SET)
                        _ = write(HuskLog.rawMarkerFD, p, strlen(p))
                        var pad: [UInt8] = Array(repeating: 0x20, count: 96)
                        _ = pad.withUnsafeMutableBytes { write(HuskLog.rawMarkerFD, $0.baseAddress, $0.count) }
                        _ = fsync(HuskLog.rawMarkerFD)
                    }
                }
                // Drain whatever C wrote but the reader thread never got to.
                //
                // QEMU's own abort messages -- assertion text, error_report --
                // go to stderr, which is a pipe read by a thread. When the
                // process aborts, that thread has usually not been scheduled
                // since the write, so the message dies in the pipe buffer and
                // the log shows the fatal signal with nothing before it. That
                // happened on the first virtio-sound boot and cost the whole
                // diagnosis: a correct command line, a device that exists, and
                // no reason given.
                //
                // read(2) and write(2) are async-signal-safe; the non-blocking
                // flag is what stops this hanging when the pipe is empty.
                if HuskLog.pipeReadFD >= 0 {
                    // Reading a file now, so this cannot block and cannot
                    // miss anything: whatever the tailer has not reached is
                    // still on disk at this descriptor's offset.
                    // A buffer allocated up front, because this one did not
                    // work: creating an array here allocates, and abort() can
                    // be raised while the allocator's lock is held -- so the
                    // drain deadlocked inside malloc and took the fsync with
                    // it. The marker was written and nothing after it, which
                    // looked exactly like "QEMU printed nothing".
                    while true {
                        let n = read(HuskLog.pipeReadFD, HuskLog.crashBuf, 8192)
                        if n <= 0 { break }
                        if HuskLog.rawLogFD >= 0 {
                            _ = write(HuskLog.rawLogFD, HuskLog.crashBuf, n)
                        }
                        if HuskLog.rawMirrorFD >= 0 {
                            _ = write(HuskLog.rawMirrorFD, HuskLog.crashBuf, n)
                        }
                    }
                }
                // Where it died.
                //
                // Six months of "FATAL SIGNAL 11" with no frames is six months
                // of guessing which of QEMU, ANGLE, the audio ring or our own
                // Swift was at fault. backtrace_symbols_fd is documented
                // async-signal-safe and writes straight to a descriptor, which
                // is the only reason it can be used here -- and the frame
                // buffer is taken at startup because nothing in a signal
                // handler may allocate.
                if HuskLog.rawLogFD >= 0 {
                    let header = "\n--- backtrace ---\n"
                    header.withCString { p in
                        _ = write(HuskLog.rawLogFD, p, strlen(p))
                    }
                    let n = backtrace(HuskLog.crashFrames, 64)
                    backtrace_symbols_fd(HuskLog.crashFrames, n, HuskLog.rawLogFD)
                }
                if HuskLog.rawLogFD >= 0 { fsync(HuskLog.rawLogFD) }
                signal(received, SIG_DFL)
                raise(received)
            }
        }
        NSSetUncaughtExceptionHandler { ex in
            HuskLog.log("crash", "uncaught exception: \(ex.name.rawValue) -- \(ex.reason ?? "")")
            HuskLog.log("crash", ex.callStackSymbols.prefix(20).joined(separator: " | "))
            HuskLog.flushNow()
        }
        log("boot", "crash handlers installed (SEGV/ABRT/ILL/FPE/SYS/BUS; "
                  + "TRAP left to the JIT guard, BUS chained after it; SIGPIPE ignored)")
    }

    // MARK: - Emitting

    /// - Parameter fromStream: true when the line came out of the captured pipe,
    ///   meaning the C side already sent it to os_log itself.
    private static func emit(_ line: String, fromStream: Bool) {
        // Belt and braces against the old NSLog feedback loop: a captured
        // line in NSLog's own format ("<date> ZCDroid[pid:tid] [ZCDroid] …")
        // is our own output coming back through stderr. Drop it rather than
        // re-emit it nested inside the next line.
        if fromStream, line.contains("] [ZCDroid] ") { return }
        // Dedupe first: a duplicate line goes nowhere (no ring, no os_log,
        // no file) except into the repeat counter, flushed as one summary
        // line when the content changes or every 1000 repeats.
        writeLock.lock()
        let key = dedupeKey(line)
        if key == lastDedupeKey {
            repeatCount += 1
            if repeatCount >= 1000 {
                writeRawLocked("[log] previous line repeated \(repeatCount) times (still repeating)")
                if bytesWritten >= logCapBytes { rotateLogsLocked() }
                repeatCount = 0
            }
            writeLock.unlock()
            return
        }
        if repeatCount > 0 {
            writeRawLocked("[log] previous line repeated \(repeatCount) times")
            repeatCount = 0
        }
        lastDedupeKey = key
        writeLock.unlock()

        ringLock.lock()
        ring.append(line)
        if ring.count > ringLimit { ring.removeFirst(ring.count - ringLimit) }
        ringLock.unlock()

        // The C side (husk-ios-jit.c, husk-display.c) writes to os_log itself as
        // well as stderr, because those are the lines most worth surviving a hard
        // crash. Mirroring them again here would double every one of them in
        // Console.app.
        if !fromStream || (!line.contains("[husk-jit]") && !line.contains("[husk-dpy]")) {
            osLog.log("\(line, privacy: .public)")
        }
        // No NSLog here: NSLog writes to stderr, which this file captures and
        // re-emits — that feedback loop nested every line inside the next
        // until the log was megabytes of prefixes with the real content
        // rotated away (1.0.1-1.0.3). The osLog Logger above is the system-log
        // copy; it does not touch stderr.

        // Written synchronously with write(2) rather than queued. An async write
        // can still be pending when the process dies, which loses exactly the
        // lines that explain why it died -- and those are the whole point of this
        // file. write(2) to a file lands in the page cache and is cheap.
        guard logFD >= 0 else { return }
        writeLock.lock()
        writeRawLocked(line)
        if bytesWritten >= logCapBytes { rotateLogsLocked() }
        writeLock.unlock()
    }

    /// Log from Swift. Lands in the same stream as QEMU's own output.
    static func log(_ category: String, _ message: String) {
        let t = Date().timeIntervalSince(startTime) * 1000
        emit(String(format: "[%9.2fms][%@] %@", t, category, message), fromStream: false)
    }

    // MARK: - Context

    /// The hardware identifier, e.g. "iPhone18,1". Which JIT routes exist on
    /// this device is decided from it and the iOS version.
    static var deviceModel: String {
        var sysinfo = utsname(); uname(&sysinfo)
        return withUnsafePointer(to: &sysinfo.machine) {
            $0.withMemoryRebound(to: CChar.self, capacity: 1) { String(cString: $0) }
        }
    }

    private static func logBanner() {
        let d = UIDevice.current
        let model = deviceModel
        let mem = ProcessInfo.processInfo.physicalMemory / (1024 * 1024)

        log("boot", "log mirrors : \(mirrorURLs.map { $0.path }.joined(separator: ", "))")
        log("boot", "================ ZC Droid starting ================")
        log("boot", "device      : \(model)")
        log("boot", "system      : \(d.systemName) \(d.systemVersion)")
        log("boot", "physical RAM: \(mem) MiB")
        log("boot", "processors  : \(ProcessInfo.processInfo.processorCount) "
                  + "(active \(ProcessInfo.processInfo.activeProcessorCount))")
        log("boot", "bundle      : \(Bundle.main.bundleIdentifier ?? "?")")
        // Which build this is, in the log itself.
        //
        // Without this a log cannot be told apart from one produced by an older
        // install, and a stale app on the phone reads exactly like a fix that
        // did not work -- which has now cost a debugging round trip. The commit
        // and date are stamped into Info.plist by package_ipa.sh.
        let info = Bundle.main.infoDictionary ?? [:]
        let version = info["CFBundleShortVersionString"] as? String ?? "?"
        let build   = info["CFBundleVersion"] as? String ?? "?"
        let commit  = info["ZCDroidBuildCommit"] as? String ?? "unstamped"
        let built   = info["ZCDroidBuildDate"] as? String ?? "?"
        log("boot", "build       : \(version) (\(build)) \(commit) built \(built)")
        log("boot", "pid         : \(getpid())")
        log("boot", "log file    : \(logFileURL.path)")
        // Every iOS 27 device except iPad8,11/8,12 enforces TXM, which is what makes
        // the debugger-assisted JIT path mandatory rather than optional.
        log("boot", "TXM expected: \(Self.expectsTXM(model: model) ? "YES" : "no")")
        log("boot", "===============================================")
    }

    static func expectsTXM(model: String) -> Bool {
        if #available(iOS 27.0, *) {
            return model != "iPad8,11" && model != "iPad8,12"
        }
        if #available(iOS 26.0, *) {
            // A14-era and newer: iPhone13,x is A14, so HW major >= 13 for phones.
            let digits = model.drop { !$0.isNumber }.prefix { $0.isNumber }
            if let major = Int(digits) {
                return model.hasPrefix("iPhone") ? major >= 13 : major >= 14
            }
        }
        return false
    }

    /// Snapshot of process memory, the figure jetsam kills on.
    static func logFootprint(_ tag: String) {
        husk_ios_jit_log_footprint(tag)
    }
}
