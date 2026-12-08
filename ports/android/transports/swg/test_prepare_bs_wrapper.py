import unittest

from prepare_bs_wrapper import order_qwdtt_wireguard_start, prioritize_qwdtt_wireguard_bootstrap


SESSION = """\t// Запрос конфига
\tif rawMode {
\t\tconfigCh <- rawConfig
\t} else {
\t\tif conf == "" {
\t\t\treturn
\t\t} else if conf != "" {
\t\t\tselect {
\t\t\tcase configCh <- conf:
\t\t\t\tconfigDelivered = true
\t\t\t\tlog.Printf("[ВОРКЕР #%d] Конфиг получен", sessionID)
\t\t\tdefault:
\t\t\t\tconfigDelivered = true
\t\t\t\tlog.Printf("[ВОРКЕР #%d] Конфиг уже был доставлен другим воркером", sessionID)
\t\t\t}
\t\t}
\t}
\tslot := &WorkerSlot{
\t\tID:     sessionID,
\t}
\td.Register(slot)
\tmcrfReleaseStream := mcrfNativeStreams.acquire()
\tdefer func() { d.Unregister(slot); mcrfReleaseStream() }()
"""

DISPATCHER = """package main
type WorkerSlot struct {
\tID     int
}
type Dispatcher struct {
\tworkers       []*WorkerSlot
}
func (d *Dispatcher) Register(w *WorkerSlot) {
\td.workers = append(d.workers, w)
\tcount := len(d.workers)
}
func (d *Dispatcher) Unregister(slot *WorkerSlot) {
\td.mu.Lock()
}
func (d *Dispatcher) readLoop() {
\t\tif pktSize <= prioThreshold {
\t\t}
}
"""


class WireGuardStartupTest(unittest.TestCase):
    def test_wireguard_config_is_published_after_registration(self):
        files = {"session.go": SESSION.encode("utf-8")}
        order_qwdtt_wireguard_start(files)
        transformed = files["session.go"].decode("utf-8")

        capture = transformed.index("pendingWgConfig = conf")
        register = transformed.index("d.Register(slot)")
        publish = transformed.index("configCh <- pendingWgConfig:")
        self.assertLess(capture, register)
        self.assertLess(register, publish)
        self.assertLess(transformed.index("configCh <- rawConfig"), register)
        self.assertNotIn("configCh <- conf:", transformed)
        self.assertEqual(1, transformed.count("configCh <- pendingWgConfig:"))

    def test_rejects_unexpected_upstream_registration(self):
        files = {"session.go": SESSION.replace("d.Unregister(slot)", "slot.Release()").encode("utf-8")}
        with self.assertRaisesRegex(ValueError, "QWDTT WireGuard startup anchors changed"):
            order_qwdtt_wireguard_start(files)

    def test_bootstrap_owner_is_resolved_by_identity_once(self):
        files = {"session.go": SESSION.encode("utf-8"),
                 "dispatcher.go": DISPATCHER.encode("utf-8")}
        order_qwdtt_wireguard_start(files)
        prioritize_qwdtt_wireguard_bootstrap(files)
        session = files["session.go"].decode("utf-8")
        dispatcher = files["dispatcher.go"].decode("utf-8")

        self.assertIn('Bootstrap: pendingWgConfig != ""', session)
        self.assertIn("w.Bootstrap && atomic.LoadUint32(&d.firstPktUp) == 0", dispatcher)
        retirement = dispatcher.split("func (d *Dispatcher) Unregister", 1)[1]
        self.assertIn("if d.bootstrapWorker == slot {\n\t\td.bootstrapWorker = nil", retirement)
        bootstrap = dispatcher.split("if d.bootstrapWorker != nil {", 1)[1]
        self.assertLess(bootstrap.index("worker == d.bootstrapWorker"), bootstrap.index("d.rrIndex = index"))
        self.assertLess(bootstrap.index("d.bootstrapWorker = nil"), bootstrap.index("if pktSize <= prioThreshold"))

    def test_bootstrap_transform_fails_before_changing_inputs(self):
        files = {"session.go": SESSION.encode("utf-8"),
                 "dispatcher.go": DISPATCHER.replace("workers       ", "workers ").encode("utf-8")}
        order_qwdtt_wireguard_start(files)
        previous = files.copy()
        with self.assertRaisesRegex(ValueError, "QWDTT bootstrap dispatcher anchors changed"):
            prioritize_qwdtt_wireguard_bootstrap(files)
        self.assertEqual(previous, files)

    def test_bootstrap_preserves_dispatcher_crlf_line_endings(self):
        files = {"session.go": SESSION.encode("utf-8"),
                 "dispatcher.go": DISPATCHER.replace("\n", "\r\n").encode("utf-8")}
        order_qwdtt_wireguard_start(files)
        prioritize_qwdtt_wireguard_bootstrap(files)
        dispatcher = files["dispatcher.go"].decode("utf-8")
        self.assertIn("if worker == d.bootstrapWorker {\r\n", dispatcher)
        self.assertNotIn("\n", dispatcher.replace("\r\n", ""))


if __name__ == "__main__":
    unittest.main()
