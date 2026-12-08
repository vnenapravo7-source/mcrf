package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.security.SecureRandom

/** Pinned Ghostlane olcRTC server recipe for an existing DION meeting. */
object AndroidDeployOlcDion {
    const val RECIPE = "olcrtc-dion"
    const val COMMIT = "353c5eb0ea1f6f09e778c2a303ff13a3ad0998e3"

    fun newKey(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }

    fun service(operation: String) = "mcrf-olcrtc-dion-" + operation.replace("-", "")

    fun statsPort(operation: String): Int {
        require(operation.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        return 22000 + (operation.replace("-", "").take(8).toLong(16) % 20000).toInt()
    }

    fun normalizeRoom(raw: String) = DionRoom.normalize(raw)

    fun validate(target: AndroidDeployTarget) {
        require(target.operationId.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        require(target.options.toString().length < 128_000)
        normalizeRoom(target.options.optString("dion_room"))
        require(target.options.optString("dion_key").matches(Regex("[a-fA-F0-9]{64}")))
        val dns = target.options.optString("dion_dns", "8.8.8.8:53")
        val dnsParts = dns.split(':')
        val octets = dnsParts.firstOrNull()?.split('.') ?: emptyList()
        require(dns.length <= 64 && dnsParts.size == 2 && octets.size == 4 && octets.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true } && dnsParts[1].toIntOrNull()?.let { it in 1..65535 } == true)
        val name = target.options.optString("dion_name", "MCRF DION")
        require(name.length in 1..128 && name.none(Char::isISOControl))
    }

    fun serviceProfile(target: AndroidDeployTarget): String {
        val room = java.net.URLEncoder.encode(normalizeRoom(target.options.getString("dion_room")), Charsets.UTF_8.name()).replace("+", "%20")
        val name = java.net.URLEncoder.encode(target.options.optString("dion_name", "MCRF DION"), Charsets.UTF_8.name()).replace("+", "%20")
        return "olcrtc://dion?vp8channel@$room#${target.options.getString("dion_key").lowercase()}\$$name"
    }

    fun validateResult(result: JSONObject, target: AndroidDeployTarget? = null) {
        val operation = result.getString("operation_id")
        require(operation.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        require(result.optString("recipe_id") == RECIPE && result.optString("service") == service(operation) && result.optString("core_commit") == COMMIT && result.optBoolean("ready"))
        require(result.optString("link_state") == "up" && result.optBoolean("dion_room_joined"))
        require(result.getJSONArray("connections").length() == 1)
        val link = result.getJSONArray("connections").getString(0)
        val profile = ServerImport.read(link).single().carrier!!
        require(profile.optString("provider") == "dion" && profile.optString("transport") == "vp8channel")
        val boundTarget = target ?: result.optJSONObject("transport_template")?.let { template ->
            val options = template.optJSONObject("options") ?: throw IllegalArgumentException("DION deployment options are missing")
            AndroidDeployTarget(template.getString("host"), sshPassword = "backup-validation-fixture", options = options, operationId = operation)
        } ?: throw IllegalArgumentException("DION deployment template is missing")
        validate(boundTarget)
        require(operation == boundTarget.operationId && link == serviceProfile(boundTarget))
    }

    fun result(target: AndroidDeployTarget, linkUp: Boolean = false) = JSONObject()
        .put("recipe_id", RECIPE).put("operation_id", target.operationId)
        .put("service", service(target.operationId)).put("core_commit", COMMIT)
        .put("ready", linkUp).put("link_state", if (linkUp) "up" else "pending").put("dion_room_joined", linkUp)
        .put("provision_requested", true).put("provision_complete", linkUp)
        .put("connections", JSONArray().put(serviceProfile(target)))

    fun build(target: AndroidDeployTarget, dir: String): String {
        validate(target)
        require(dir.matches(Regex("/tmp/mcrf-deploy-[a-f0-9]{32}")))
        val room = normalizeRoom(target.options.getString("dion_room"))
        val key = target.options.getString("dion_key").lowercase()
        val dns = target.options.optString("dion_dns", "8.8.8.8:53")
        val statsPort = statsPort(target.operationId)
        val encoded = Base64.getEncoder().encodeToString(result(target, linkUp = true).toString().toByteArray())
        fun q(value: String) = AndroidDeployPlan.quote(value)
        return listOf(
            "set -eu", "umask 077", "test \"\$(id -u)\" = 0", "rm -f -- \"\$0\"",
            "missing_deps=''; for package in ca-certificates curl git python3 tar; do if ! dpkg-query -W -f='\${Status}' \"\$package\" 2>/dev/null | grep -Fxq 'install ok installed'; then missing_deps=\"\$missing_deps \$package\"; fi; done",
            "if [ -n \"\$missing_deps\" ]; then export DEBIAN_FRONTEND=noninteractive; apt-get update -qq; apt-get install -y -qq --no-upgrade --no-install-recommends \$missing_deps; fi",
            "case \"\$(uname -m)\" in x86_64) arch=amd64; sha=d0f743b33e8d8945e6b1f432edd15785c70507121d6e2a723b21285eddf8b57b;; aarch64|arm64) arch=arm64; sha=211ffced9dcb9633a55eac6364816ec0ddd951389a740e88fa8b3337971bdda0;; *) exit 1;; esac",
            "stage=\"/tmp/mcrf-olcrtc-@OPERATION@\"; test ! -e \"\$stage\"; install -d -m 700 \"\$stage\"; cd \"\$stage\"",
            "created_root=0; created_unit=0",
            "trap 'status=\$?; trap - EXIT HUP INT TERM; cd /; if [ \$status -ne 0 ]; then if [ \$created_unit -eq 1 ]; then systemctl disable --now @SERVICE@.service >/dev/null 2>&1 || true; rm -f -- /etc/systemd/system/@SERVICE@.service; systemctl daemon-reload >/dev/null 2>&1 || true; fi; if [ \$created_root -eq 1 ]; then rm -rf -- /opt/@SERVICE@; fi; fi; rm -rf -- \$stage; exit \$status' EXIT",
            "trap 'exit 1' HUP INT TERM",
            "test -z \"\$(ss -ltnH 'sport = :@STATSPORT@')\"",
            "export GOCACHE=\"\$stage/gocache\" GOPATH=\"\$stage/gopath\" GOMODCACHE=\"\$stage/gomodcache\" GOTOOLCHAIN=local",
            "curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --tlsv1.2 \"https://go.dev/dl/go1.26.8.linux-\$arch.tar.gz\" -o go.tar.gz",
            "printf '%s  go.tar.gz\\n' \"\$sha\" | sha256sum -c - >/dev/null",
            "test ! -e /opt/@SERVICE@ && test ! -e /etc/systemd/system/@SERVICE@.service",
            "install -d -m 700 source toolchain", "mkdir -m 700 /opt/@SERVICE@; created_root=1", "git -C source init --quiet",
            "git -C source remote add origin https://github.com/ghostlane-project/olcrtc.git",
            "git -C source fetch --quiet --depth 1 origin @COMMIT@", "git -C source checkout --quiet --detach FETCH_HEAD",
            "test \"\$(git -C source rev-parse HEAD)\" = @COMMIT@", "mkdir -p toolchain/go", "tar -xzf go.tar.gz -C toolchain/go --strip-components=1",
            "install -m 0644 source/LICENSE /opt/@SERVICE@/LICENSE", "install -m 0644 source/NOTICE /opt/@SERVICE@/NOTICE",
            "awk '/^(MemAvailable|SwapFree):/ { total+=\$2 } END { exit total < 786432 }' /proc/meminfo || { echo 'Недостаточно доступной памяти и swap для сборки olcRTC' >&2; exit 1; }",
            "(cd source && ../toolchain/go/bin/go mod verify && GOMAXPROCS=1 GOMEMLIMIT=350MiB CGO_ENABLED=0 nice -n 10 ../toolchain/go/bin/go build -p=1 -mod=readonly -trimpath -ldflags='-s -w' -o /opt/@SERVICE@/olcrtc ./cmd/olcrtc)",
            "python3 - <<'MCRF_CONFIG'", "import json,os", "root='/opt/@SERVICE@'",
            "data={'mode':'srv','auth':{'provider':'dion'},'room':{'id':@ROOM@},'crypto':{'key':@KEY@},'net':{'transport':'vp8channel','dns':@DNS@},'liveness':{'interval':'10s','timeout':'15s','failures':4},'vp8':{'fps':30,'batch_size':64},'stats':{'listen':'127.0.0.1:@STATSPORT@'},'debug':False}",
            "with open(root+'/server.yaml','x',encoding='utf-8') as f: json.dump(data,f,separators=(',',':'))", "os.chmod(root+'/server.yaml',0o600)",
            "unit='''[Unit]\\nDescription=MCRF olcRTC DION relay\\nAfter=network-online.target\\nWants=network-online.target\\n[Service]\\nType=simple\\nUser=mcrf-olcrtc\\nGroup=mcrf-olcrtc\\nExecStart=/opt/@SERVICE@/olcrtc /opt/@SERVICE@/server.yaml\\nRestart=on-failure\\nRestartSec=5\\nTimeoutStopSec=15\\nKillSignal=SIGTERM\\nNoNewPrivileges=yes\\nPrivateTmp=yes\\nPrivateDevices=yes\\nProtectSystem=strict\\nProtectHome=yes\\nProtectKernelTunables=yes\\nProtectKernelModules=yes\\nProtectControlGroups=yes\\nRestrictSUIDSGID=yes\\nLockPersonality=yes\\nCapabilityBoundingSet=\\nRestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX AF_NETLINK\\nUMask=0077\\n[Install]\\nWantedBy=multi-user.target\\n'''",
            "with open('unit.service','x',encoding='utf-8') as f: f.write(unit)", "MCRF_CONFIG",
            "( set -C; : > /etc/systemd/system/@SERVICE@.service ); created_unit=1",
            "cat unit.service > /etc/systemd/system/@SERVICE@.service",
            "chown -R root:root /opt/@SERVICE@", "chmod 0755 /opt/@SERVICE@ /opt/@SERVICE@/olcrtc",
            "if ! getent group mcrf-olcrtc >/dev/null; then groupadd --system mcrf-olcrtc; fi",
            "if ! id mcrf-olcrtc >/dev/null 2>&1; then useradd --system --no-create-home --gid mcrf-olcrtc --shell /usr/sbin/nologin mcrf-olcrtc; fi",
            "id -Gn mcrf-olcrtc | tr ' ' '\\n' | grep -Fxq mcrf-olcrtc || { echo 'Существующая учётная запись mcrf-olcrtc не входит в группу службы' >&2; exit 1; }",
            "chown root:mcrf-olcrtc /opt/@SERVICE@/server.yaml", "chmod 0640 /opt/@SERVICE@/server.yaml",
            "systemctl daemon-reload", "systemctl enable --now @SERVICE@.service",
            "link_state=''; for attempt in \$(seq 1 90); do stats=\$(curl --fail --silent --show-error --max-time 2 http://127.0.0.1:@STATSPORT@/stats 2>/dev/null || true); link_state=\$(printf '%s' \"\$stats\" | python3 -c 'import json,sys; print(json.load(sys.stdin).get(\"link\",\"\"))' 2>/dev/null || true); if [ \"\$link_state\" = up ]; then break; fi; sleep 1; done; test \"\$link_state\" = up; systemctl is-active --quiet @SERVICE@.service",
            "cd /", "rm -rf -- \"\$stage\"", "trap - EXIT HUP INT TERM", "printf 'MCRF_RESULT|%s\\n' @RESULT@"
        ).joinToString("\n")
            .replace("@SERVICE@", service(target.operationId)).replace("@COMMIT@", COMMIT)
            .replace("@OPERATION@", target.operationId.replace("-", ""))
            .replace("@ROOM@", q(room)).replace("@KEY@", q(key)).replace("@DNS@", q(dns)).replace("@STATSPORT@", statsPort.toString()).replace("@RESULT@", q(encoded)) + "\n"
    }
}
