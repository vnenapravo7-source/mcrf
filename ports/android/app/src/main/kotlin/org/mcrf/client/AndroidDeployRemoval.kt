package org.mcrf.client

internal object AndroidDeployRemoval {
    private const val units="/etc/systemd/system/"
    fun paths(recipe:String,operation:String):List<String> {
        require(java.util.UUID.fromString(operation).toString()==operation)
        return when(recipe) {
            "3xui"->listOf("/usr/local/x-ui","/etc/x-ui","/usr/bin/x-ui",units+"x-ui.service")
            "openflux"->listOf("/opt/openflux-deploy","/etc/openflux-deploy","/var/lib/openflux-deploy",
                "/usr/local/lib/openflux-deploy",units+"openflux-panel.service",units+"openflux-update.service",units+"openflux-update.timer")
            "swg"->listOf("/opt/swg-panel","/etc/swg-panel","/var/lib/swg-panel","/opt/swg-sub","/opt/swg-agent",
                "/opt/swg-noded","/etc/swg-agent","/etc/swg-sub","/var/lib/swg-noded","/var/log/swg-agent",
                "/var/lib/swg-update.stamp","/var/www/wgstats","/usr/local/bin/swg-passwd","/usr/local/bin/swg-logs",
                "/usr/local/bin/swg-netctl","/usr/local/bin/swg-netctl-due","/usr/local/bin/swg-update",
                "/usr/local/bin/swg-update-check")+
                listOf("swg-panel-server.service","swg-noded.service","swg-sub.service","swg-netctl.service",
                    "swg-netctl.timer","swg-update.service","swg-update.timer","swg-update.path")
                    .flatMap {listOf(units+it,units+it+".d")}
            AndroidDeployOlcDion.RECIPE->AndroidDeployOlcDion.service(operation).let {listOf("/opt/"+it,units+it+".service")}
            else->emptyList()
        }
    }

    private fun quote(value:String)=AndroidDeployPlan.quote(value)
    fun marker(recipe:String,operation:String):String {
        require(paths(recipe,operation).isNotEmpty())
        return "/var/lib/mcrf-autodeploy/$recipe-$operation.json"
    }

    private fun lock(recipe:String)=
        "set -eu\numask 077\nmkdir /run/mcrf-autodeploy 2>/dev/null || true\n"+
            "test ! -L /run/mcrf-autodeploy && test \"\$(LC_ALL=C stat -c '%u:%a:%F' /run/mcrf-autodeploy)\" = '0:700:directory' || exit 1\n"+
            "exec 9>/run/mcrf-autodeploy/$recipe.lock\nflock 9\n"

    fun wrap(recipe:String,operation:String,command:String):String {
        val owned=paths(recipe,operation)
        if(owned.isEmpty())return command
        val probe=owned.joinToString(" && ") {"test ! -e "+quote(it)+" && test ! -L "+quote(it)}
        val unitProbe=owned.filter { it.startsWith(units)&&!it.endsWith(".d") }.joinToString(" && ") {
            "test \"\$(systemctl show -p LoadState --value "+quote(it.removePrefix(units))+")\" = not-found"
        }
        return lock(recipe)+"( $probe && $unitProbe ) || { echo 'MCRF: deployment paths or services already exist' >&2; exit 1; }\n"+
            "$command 9>&-\n"+script("record",recipe,operation)
    }

    fun remove(recipe:String,operation:String)=lock(recipe)+script("remove",recipe,operation)

    private fun script(mode:String,recipe:String,operation:String):String =
        "python3 - "+(listOf(mode,marker(recipe,operation))+paths(recipe,operation)).joinToString(" ",transform=::quote)+
            " <<'MCRF_OWNERSHIP'\n"+python+"\nMCRF_OWNERSHIP\n"

    private val python="""
import json, os, re, shutil, stat, subprocess, sys
from pathlib import Path

mode, receipt, *allowed = sys.argv[1:]
base = Path(receipt).parent
if mode == "record":
    base.mkdir(mode=0o700, exist_ok=True)
if base.resolve() != base or base.stat().st_uid != 0 or stat.S_IMODE(base.stat().st_mode) != 0o700:
    raise SystemExit("Unsafe MCRF receipt directory")

def identity(name):
    p = Path(name)
    if p.parent.resolve() != p.parent:
        raise SystemExit("Unsafe deployment parent path")
    s = p.lstat()
    return [s.st_dev, s.st_ino, stat.S_IFMT(s.st_mode)]

if mode == "record":
    owned = {p: identity(p) for p in allowed if os.path.lexists(p)}
    if owned:
        if os.path.lexists(receipt + ".removed"):
            raise SystemExit("This installation ID has already been used")
        fd = os.open(receipt, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "w") as out:
            json.dump(owned, out)
    sys.exit(0)

completed = receipt + ".removed"
already_removed = not os.path.lexists(receipt)
fd = os.open(completed if already_removed else receipt, os.O_RDONLY | os.O_NOFOLLOW)
with os.fdopen(fd) as inp:
    st = os.fstat(inp.fileno())
    if not stat.S_ISREG(st.st_mode) or st.st_uid != 0 or stat.S_IMODE(st.st_mode) != 0o600:
        raise SystemExit("Invalid MCRF ownership receipt")
    owned = json.load(inp)
if not isinstance(owned, dict) or not owned or set(owned) - set(allowed):
    raise SystemExit("Invalid MCRF deployment paths")
if already_removed:
    sys.exit(0)
with open("/proc/self/mountinfo") as inp:
    mounts = [re.sub(r"\\([0-7]{3})",lambda m:chr(int(m[1],8)),line.split()[4]) for line in inp]
def verify(p):
    if any(m == p or m.startswith(p + "/") for m in mounts):
        raise SystemExit("Mount detected inside deployment: " + p)
    if os.path.lexists(p) and identity(p) != owned[p]:
        raise SystemExit("Deployment path was replaced: " + p)

present = [p for p in owned if os.path.lexists(p)]
for p in owned:
    verify(p)
unit_files = [p for p in present if p.startswith("/etc/systemd/system/") and not p.endswith(".d")]
for p in unit_files:
    fragment = subprocess.check_output(["systemctl", "show", "-p", "FragmentPath", "--value", Path(p).name], text=True).strip()
    if fragment != p:
        raise SystemExit("Unit does not match the recorded deployment")
if unit_files:
    names = [Path(p).name for p in unit_files]
    names.sort(key=lambda name: not name.endswith((".timer", ".path")))
    subprocess.run(["systemctl", "stop", *names], check=True)
    subprocess.run(["systemctl", "disable", *names], check=True)
for p in present:
    verify(p)
    if not os.path.lexists(p):
        continue
    if stat.S_ISDIR(identity(p)[2]):
        shutil.rmtree(p)
    else:
        os.unlink(p)
if unit_files:
    subprocess.run(["systemctl", "daemon-reload"], check=True)
os.replace(receipt, completed)
""".trimIndent()
}
