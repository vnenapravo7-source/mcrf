"""Stage prerequisites for the isolated Xray primary worker from the pinned Go source."""

import argparse
import hashlib
import shutil
from pathlib import Path


ROOT = Path(__file__).resolve().parent
GEO_DATA = {
    "geosite.dat": "74b9bfa22098c8a248e20870cf7f2a720d30e6fb778a93a9dfeb57ddd2b2c450",
    "geoip.dat": "00e3003d790c8e28cc5a177d296226dc0f630c296382abd00e6222064ecdc5a0",
}
GEO_LOADER = Path("common/platform/filesystem/file.go")
DIALER = Path("transport/internet/system_dialer.go")
DIAL_DISPATCH = Path("transport/internet/dialer.go")
ANDROID_TUN = Path("proxy/tun/tun_android.go")
TUN_HANDLER = Path("proxy/tun/handler.go")
SOCKS_CLIENT = Path("proxy/socks/client.go")
SOCKS_PROTOCOL = Path("proxy/socks/protocol.go")
SOCKS_SERVER = Path("proxy/socks/server.go")
SHADOWSOCKS_CLIENT = Path("proxy/shadowsocks/client.go")
OUTBOUND_CONFIG = Path("infra/conf/xray.go")
PINNED_HASHES = {
    TUN_HANDLER: "4a426bbdf32dbc28cd0a505dbef83e9db620ba8ef234fa23e5bcbd50fa8b31ba",
    DIALER: "dc43755d66b31edf36465f7ecd6f5a4701da53cdf0fc57596b421741161e05c9",
    DIAL_DISPATCH: "c5493d7f4b0fb6826d02f6e7a3a49c1af676e321e325df99b87b556e19ef1e2f",
    ANDROID_TUN: "e8d2fcea37a436f6a30d92f83f0ba82a597ada7ead4ea60a24640ff91d712548",
    SOCKS_CLIENT: "a601c588371824d2a58a3fd9150bd6e0831a2414bc609cd9a529aa9187eb4e8d",
    SOCKS_PROTOCOL: "40f68c35d50c64662121180f315e84d3713e079b64e8b0944c91c4bce1c848b4",
    SOCKS_SERVER: "2410aa82f9cdd4da94b9647e35242479e23dbb1a0b207499717db6a950021aa1",
    SHADOWSOCKS_CLIENT: "2955955fe742421f667cc00c07a53fd9074dfd5907ff18dc6f188197fd5016bd",
    OUTBOUND_CONFIG: "e77ef2bd16254eb523e69c33e25ffa5dea6a15c636e568b1242828a9dbe64da7",
}


def prepare(source: Path, destination: Path, geodata: Path | None = None) -> None:
    source = source.resolve(strict=True)
    destination = destination.resolve()
    if destination.exists() or destination.is_relative_to(source):
        raise ValueError("Xray primary overlay requires a fresh directory outside the input tree")
    for relative, expected in PINNED_HASHES.items():
        if hashlib.sha256((source / relative).read_bytes()).hexdigest() != expected:
            raise ValueError(f"Pinned Xray source differs: {relative}")
    if geodata is not None:
        if hashlib.sha256((source / GEO_LOADER).read_bytes()).hexdigest() != "2ae9ffb3a8d67d01d5643933a8206f136c08dc915074289c011098a29c374321":
            raise ValueError("Pinned Xray geodata loader differs")
        for name, digest in GEO_DATA.items():
            if hashlib.sha256((geodata / name).read_bytes()).hexdigest() != digest:
                raise ValueError("Pinned primary geodata differs: " + name)

    dialer = (source / DIALER).read_text(encoding="utf-8")
    callback_failure = 'errors.LogInfoInner(ctx, err, "failed to apply external controller")'
    dial_start = '\terrors.LogDebug(ctx, "dialing to "+dest.String())'
    eligible = 'if sockopt != nil || len(Controllers) > 0 {'
    socket_control = 'return c.Control(func(fd uintptr) {\n'
    if dialer.count(dial_start) != 1 or dialer.count(eligible) != 1 or dialer.count(callback_failure) != 2 or dialer.count(socket_control) != 2:
        raise ValueError("Pinned Xray socket controls differ")
    dialer = dialer.replace(callback_failure, 'return errors.New("external socket control rejected").Base(err)')
    dialer = dialer.replace(
        dial_start,
        '\tguard := mcrfPrimarySocketGuard.Load()\n'
        '\tif guard == nil {\n\t\treturn nil, errors.New("primary socket guard unavailable")\n\t}\n'
        '\tif dest.Address == nil || !dest.Address.Family().IsIP() {\n'
        '\t\treturn nil, errors.New("primary socket requires a resolved destination")\n\t}\n'
        + dial_start,
    )
    dialer = dialer.replace(eligible, '{')
    dialer = dialer.replace(socket_control, 'return guard.control(c, func(fd uintptr) error {\n')
    for destination_address in ('destAddr.String()', 'address'):
        inner_log = 'errors.LogInfo' if destination_address == 'destAddr.String()' else 'errors.LogInfoInner'
        old = (
            f'if err := applyOutboundSocketOptions(network, {destination_address}, fd, sockopt); err != nil {{\n'
            f'\t\t\t\t\t\t{inner_log}(ctx, err, "failed to apply socket options")\n'
            '\t\t\t\t\t}\n\t\t\t\t}'
        )
        if dialer.count(old) != 1:
            raise ValueError("Pinned Xray outbound socket options differ")
        dialer = dialer.replace(
            old, f'return applyOutboundSocketOptions(network, {destination_address}, fd, sockopt)\n'
            '\t\t\t\t}\n\t\t\t\treturn nil',
        )
    # An alternative dialer bypasses the mandatory default-dialer guard.
    alternative_assignment = "\teffectiveSystemDialer = dialer"
    if dialer.count(alternative_assignment) != 1:
        raise ValueError("Pinned Xray alternative dialer differs")
    dialer = dialer.replace(
        alternative_assignment,
        '\tif _, ok := dialer.(*DefaultSystemDialer); !ok {\n'
        '\t\tpanic("alternative dialer disabled in Xray primary worker")\n\t}\n'
        + alternative_assignment,
    )

    dispatch = (source / DIAL_DISPATCH).read_text(encoding="utf-8")
    entry = "func DialSystem(ctx context.Context, dest net.Destination, sockopt *SocketConfig) (net.Conn, error) {"
    if dispatch.count(entry) != 1:
        raise ValueError("Pinned Xray dial dispatcher differs")
    # Resolve only an explicit instance-DNS strategy before the numeric guard.
    # Keep rejection ahead of SRV/TXT and every system-dialer fallback.
    dispatch = dispatch.replace(
        entry,
        entry + '\n\tif dest.Address != nil && dest.Address.Family().IsDomain() && sockopt != nil && sockopt.DomainStrategy.HasStrategy() {\n'
        '\t\tclient, _ := instanceFeatures(ctx)\n'
        '\t\tips, err := LookupForIPWithClient(client, dest.Address.Domain(), sockopt.DomainStrategy, nil)\n'
        '\t\tif err != nil || len(ips) == 0 { return nil, errors.New("primary instance DNS resolution failed").Base(err) }\n'
        '\t\tdest.Address = net.IPAddress(ips[0])\n\t}\n'
        '\tif dest.Address == nil || !dest.Address.Family().IsIP() {\n'
        '\t\treturn nil, errors.New("primary socket requires a resolved destination")\n\t}',
    )

    handler = (source / TUN_HANDLER).read_text(encoding="utf-8")
    hook = "\tsource := net.DestinationFromAddr(remote)"
    if handler.count(hook) != 1:
        raise ValueError("Pinned Xray TUN connection lifecycle differs")
    handler = handler.replace(hook, hook + "\n\tdefer trackPrimaryConnection(destination)()")

    socks_client = (source / SOCKS_CLIENT).read_text(encoding="utf-8")
    socks_edits = {
        "\tdest := server.Destination": "\tdest := server.Destination\n\townedFlow := mcrfAWGFlowTarget(dest)",
        "\t\trawConn, err := dialer.Dial(ctx, dest)": """\t\tvar rawConn stat.Connection
\t\tvar err error
\t\tif ownedFlow {
\t\t\trawConn, err = mcrfDialAWGFlow(ctx, dest)
\t\t} else {
\t\t\trawConn, err = dialer.Dial(ctx, dest)
\t\t}""",
        "\tudpRequest, err := ClientHandshake(request, conn, conn)": """\tvar ownedUDP stat.Connection
\tif ownedFlow && request.Command == protocol.RequestCommandUDP {
\t\tsocket, err := mcrfAWGListenUDP()
\t\tif err != nil { return err }
\t\tdefer socket.Close()
\t\townedUDP = socket
\t}
\thandshakeRequest := *request
\tif ownedUDP != nil {
\t\tlocal := net.DestinationFromAddr(ownedUDP.LocalAddr())
\t\thandshakeRequest.Address, handshakeRequest.Port = local.Address, local.Port
\t}
\tudpRequest, err := clientHandshake(&handshakeRequest, conn, conn, ownedUDP != nil)""",
        "\t\tudpConn, err := dialer.Dial(ctx, udpRequest.Destination())": """\t\tif udpRequest == nil { return errors.New("missing UDP relay") }
\t\tvar udpConn stat.Connection
\t\tvar err error
\t\tif ownedUDP != nil {
\t\t\tudpConn, err = mcrfAWGDatagramLink(ownedUDP, udpRequest.Destination())
\t\t} else {
\t\t\tudpConn, err = dialer.Dial(ctx, udpRequest.Destination())
\t\t}""",
    }
    for old, new in socks_edits.items():
        if socks_client.count(old) != 1:
            raise ValueError("Pinned Xray AWG SOCKS hook differs")
        socks_client = socks_client.replace(old, new)

    socks_protocol = (source / SOCKS_PROTOCOL).read_text(encoding="utf-8")
    handshake = "func ClientHandshake(request *protocol.RequestHeader, reader io.Reader, writer io.Writer) (*protocol.RequestHeader, error) {"
    implicit_udp = "\tif request.Command == protocol.RequestCommandUDP {\n\t\tcommon.Must2(b.Write([]byte{1, 0, 0, 0, 0, 0, 0 /* RFC 1928 */}))"
    if socks_protocol.count(handshake) != 1 or socks_protocol.count(implicit_udp) != 1:
        raise ValueError("Pinned Xray SOCKS UDP handshake differs")
    socks_protocol = socks_protocol.replace(
        handshake,
        handshake + "\n\treturn clientHandshake(request, reader, writer, false)\n}\n\n"
        + "func clientHandshake(request *protocol.RequestHeader, reader io.Reader, writer io.Writer, explicitUDPSource bool) (*protocol.RequestHeader, error) {",
    ).replace(implicit_udp, implicit_udp.replace("protocol.RequestCommandUDP {", "protocol.RequestCommandUDP && !explicitUDPSource {"))
    socks_server = (source / SOCKS_SERVER).read_text(encoding="utf-8")
    tcp = "\t\tfirstbyte := make([]byte, 1)"
    protocol = "\t\tif firstbyte[0] != 5 && firstbyte[0] != 4"
    if socks_server.count(tcp) != 1 or socks_server.count(protocol) != 1:
        raise ValueError("Pinned Xray SOCKS relay listener differs")
    socks_server = socks_server.replace(
        tcp,
        "\t\tinbound := session.InboundFromContext(ctx)\n"
        "\t\tprivateRelay := inbound != nil && inbound.Tag == mcrfAWGRelayTag\n"
        "\t\tif privateRelay {\n"
        "\t\t\tif err := mcrfAWGProveRelay(conn); err != nil { return err }\n\t\t}\n" + tcp,
    ).replace(protocol, '\t\tif privateRelay && firstbyte[0] != 5 { return errors.New("AWG relay requires SOCKS5") }\n' + protocol)

    # Keep the authenticated SS destination header separate from already queued
    # application data. In particular, do not coalesce an Android TLS ClientHello
    # into the first encrypted socket write.
    shadowsocks_client = (source / SHADOWSOCKS_CLIENT).read_text(encoding="utf-8")
    first_payload = "\t\t\tif err = buf.CopyOnceTimeout(link.Reader, bodyWriter, time.Millisecond*100);"
    flush = ("\t\t\tif err := bufferedWriter.SetBuffered(false); err != nil {\n"
             "\t\t\t\treturn err\n\t\t\t}\n\n")
    if shadowsocks_client.count(first_payload) != 1 or shadowsocks_client.count(flush) != 1:
        raise ValueError("Pinned Xray Shadowsocks first payload differs")
    shadowsocks_client = shadowsocks_client.replace(flush, "").replace(first_payload, flush + first_payload)

    # An explicit VLESS security=none is configuration supplied by the user.
    # Keep upstream's default rejection for omitted security and other protocols.
    outbound_config = (source / OUTBOUND_CONFIG).read_text(encoding="utf-8")
    security_check = ("\tif err := validateOutboundTransportSecurity(rawConfig, senderSettings); err != nil {\n"
                      "\t\treturn nil, err\n\t}\n")
    if outbound_config.count(security_check) != 1:
        raise ValueError("Pinned Xray transport security check differs")
    outbound_config = outbound_config.replace(
        security_check,
        '\texplicitPlainVless := c.Protocol == "vless" && c.StreamSetting != nil && c.StreamSetting.Security == "none"\n'
        "\tif !explicitPlainVless {\n"
        "\t\tif err := validateOutboundTransportSecurity(rawConfig, senderSettings); err != nil {\n"
        "\t\t\treturn nil, err\n\t\t}\n\t}\n",
    )

    shutil.copytree(source, destination)
    for relative in PINNED_HASHES:
        (destination / relative).chmod(0o600)
    (destination / DIALER).write_text(dialer, encoding="utf-8", newline="\n")
    (destination / DIAL_DISPATCH).write_text(dispatch, encoding="utf-8", newline="\n")
    (destination / TUN_HANDLER).write_text(handler, encoding="utf-8", newline="\n")
    (destination / SOCKS_CLIENT).write_text(socks_client, encoding="utf-8", newline="\n")
    (destination / SOCKS_PROTOCOL).write_text(socks_protocol, encoding="utf-8", newline="\n")
    (destination / SOCKS_SERVER).write_text(socks_server, encoding="utf-8", newline="\n")
    (destination / SHADOWSOCKS_CLIENT).write_text(shadowsocks_client, encoding="utf-8", newline="\n")
    (destination / OUTBOUND_CONFIG).write_text(outbound_config, encoding="utf-8", newline="\n")
    for path in (
        ANDROID_TUN,
        TUN_HANDLER.with_name("mcrf_primary_connections.go"),
        TUN_HANDLER.with_name("mcrf_primary_connections_test.go"),
        ANDROID_TUN.with_name("mcrf_primary_tun_android_test.go"),
        DIALER.with_name("mcrf_primary_socket.go"),
        DIALER.with_name("mcrf_primary_socket_test.go"),
        SOCKS_CLIENT.with_name("mcrf_awg_socks.go"),
    ):
        shutil.copyfile(ROOT / (path.name + ".txt"), destination / path)
    shutil.copytree(ROOT / "native", destination / "mcrfprimary")
    if geodata is not None:
        loader = (destination / GEO_LOADER).read_text(encoding="utf-8")
        entry = "func OpenAsset(file string) (io.ReadCloser, error) {"
        if loader.count(entry) != 1:
            raise ValueError("Pinned asset loader entry differs")
        loader = loader.replace(entry, entry + "\n\tif reader, ok := mcrfPrimaryOpenGeoData(file); ok { return reader, nil }")
        (destination / GEO_LOADER).chmod(0o600)
        (destination / GEO_LOADER).write_text(loader, encoding="utf-8", newline="\n")
        shutil.copyfile(ROOT / "mcrf_primary_geodata.go.txt", destination / GEO_LOADER.parent / "mcrf_primary_geodata.go")
        assets = destination / GEO_LOADER.parent / "mcrf-primary-geodata"
        assets.mkdir()
        for name in GEO_DATA:
            shutil.copyfile(geodata / name, assets / name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    prepare(args.source, args.destination)
