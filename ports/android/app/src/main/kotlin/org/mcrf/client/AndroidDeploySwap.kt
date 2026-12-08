package org.mcrf.client

internal object AndroidDeploySwap {
    const val KEY = "install_swap"

    fun command(recipe: String): String {
        val installReserve = when (recipe) {
            AndroidDeployOlcDion.RECIPE -> 3_221_225_472L
            else -> 1_073_741_824L
        }
        return """
            set -eu
            umask 077
            skip() { printf '%s\n' "Swap: @D@1"; exit 0; }
            command -v flock >/dev/null && command -v swapon >/dev/null &&
                command -v mkswap >/dev/null || skip 'системные инструменты недоступны'
            exec 9>/run/mcrf-autodeploy-swap.lock
            flock -w 10 9 || skip 'уже выполняется другая настройка'
            goal=1073741824
            reserve=@RESERVE@
            active=@D@(swapon --bytes --noheadings --show=SIZE) || skip 'не удалось проверить текущий swap'
            current=@D@(printf '%s\n' "@D@active" | awk '{sum+=@D@1} END {printf "%.0f", sum}')
            [ "@D@current" -lt "@D@goal" ] || skip 'уже есть не менее 1 ГБ'
            mib=@D@(((goal - current + 1048575 + 4096) / 1048576))
            bytes=@D@((mib * 1048576))
            root_device=@D@(stat -c %d /)
            for path in / /tmp /var/cache /opt; do
                available=@D@(df -PB1 "@D@path" | awk 'NR == 2 {print @D@4}')
                case "@D@available" in ''|*[!0-9]*) skip 'не удалось проверить свободное место';; esac
                required=@D@((goal + reserve))
                if [ "@D@(stat -c %d "@D@path")" = "@D@root_device" ]; then
                    required=@D@((required + bytes))
                fi
                [ "@D@available" -ge "@D@required" ] || skip 'недостаточно места с учётом установки и резерва 1 ГБ'
            done
            [ -f /etc/fstab ] && [ ! -L /etc/fstab ] || skip 'не удалось проверить /etc/fstab'
            swap_file=@D@(mktemp /mcrf-autodeploy-swap.XXXXXXXX)
            fstab_tmp=
            activated=0
            keep=0
            cleanup() {
                if [ -n "@D@fstab_tmp" ]; then rm -f -- "@D@fstab_tmp"; fi
                if [ "@D@keep" -eq 1 ]; then return; fi
                if [ "@D@activated" -eq 1 ] && ! swapoff "@D@swap_file"; then return; fi
                rm -f -- "@D@swap_file"
            }
            trap cleanup EXIT
            trap 'exit 1' HUP INT TERM
            chmod 600 "@D@swap_file"
            dd if=/dev/zero of="@D@swap_file" bs=1M count="@D@mib" conv=fsync status=none ||
                skip 'не удалось выделить файл'
            mkswap "@D@swap_file" >/dev/null && swapon "@D@swap_file" ||
                skip 'сервер не разрешил включить файл подкачки'
            activated=1
            fstab_tmp=@D@(mktemp /etc/.fstab.mcrf.XXXXXXXX)
            cp -p /etc/fstab "@D@fstab_tmp"
            printf '\n%s none swap sw 0 0\n' "@D@swap_file" >> "@D@fstab_tmp"
            mv -f -- "@D@fstab_tmp" /etc/fstab
            keep=1
            printf '%s\n' 'Swap: включён, запись сохранена в /etc/fstab'
        """.trimIndent().replace("@D@", "$").replace("@RESERVE@", installReserve.toString())
    }
}
