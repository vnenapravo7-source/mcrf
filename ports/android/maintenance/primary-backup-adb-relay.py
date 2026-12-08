"""Forward one owned phone's LAN SOCKS connections to an ADB-forwarded loopback port."""

import argparse
import asyncio
from ipaddress import IPv4Address, IPv4Network


PRIVATE_NETWORKS = tuple(
    IPv4Network(network) for network in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
)


def lab_address(value):
    try:
        address = IPv4Address(value)
    except ValueError as error:
        raise argparse.ArgumentTypeError("Expected a private IPv4 address") from error
    if not any(address in network for network in PRIVATE_NETWORKS):
        raise argparse.ArgumentTypeError("Expected a private IPv4 address")
    return str(address)


def local_port(value):
    try:
        port = int(value)
    except ValueError as error:
        raise argparse.ArgumentTypeError("Expected a port from 1024 to 65535") from error
    if not 1024 <= port <= 65535:
        raise argparse.ArgumentTypeError("Expected a port from 1024 to 65535")
    return port


async def transfer(reader, writer):
    while block := await asyncio.wait_for(reader.read(16384), timeout=30):
        writer.write(block)
        await asyncio.wait_for(writer.drain(), timeout=10)
    if writer.can_write_eof():
        writer.write_eof()


async def relay(options):
    sessions = set()
    counts = {"accepted": 0, "scope_denied": 0, "adb_connected": 0, "io_errors": 0}

    def counted(key):
        counts[key] += 1
        print(" ".join(f"{name}={value}" for name, value in counts.items()), flush=True)

    async def accept(reader, writer):
        peer = writer.get_extra_info("peername")
        if not peer or peer[0] != options.phone or len(sessions) >= 32:
            counted("scope_denied")
            writer.close()
            return
        session = asyncio.current_task()
        sessions.add(session)
        upstream = None
        directions = []
        try:
            counted("accepted")
            upstream_input, upstream = await asyncio.wait_for(
                asyncio.open_connection("127.0.0.1", options.adb_forward_port), timeout=3
            )
            counted("adb_connected")
            directions = [
                asyncio.create_task(transfer(reader, upstream)),
                asyncio.create_task(transfer(upstream_input, writer)),
            ]
            await asyncio.gather(*directions)
        except (OSError, asyncio.TimeoutError):
            counted("io_errors")
        finally:
            for direction in directions:
                direction.cancel()
            if upstream is not None:
                upstream.close()
            writer.close()
            await asyncio.gather(*directions, return_exceptions=True)
            sessions.discard(session)

    async with await asyncio.start_server(accept, options.bind, options.relay_port, backlog=32):
        print("READY", flush=True)
        try:
            await asyncio.sleep(320)
        finally:
            for session in tuple(sessions):
                session.cancel()
            await asyncio.gather(*tuple(sessions), return_exceptions=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", type=lab_address, required=True)
    parser.add_argument("--phone", type=lab_address, required=True)
    parser.add_argument("--relay-port", type=local_port, required=True)
    parser.add_argument("--adb-forward-port", type=local_port, required=True)
    args = parser.parse_args()
    if args.bind == args.phone or args.relay_port == args.adb_forward_port:
        parser.error("Use distinct host/phone addresses and relay/ADB ports")
    try:
        asyncio.run(relay(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
