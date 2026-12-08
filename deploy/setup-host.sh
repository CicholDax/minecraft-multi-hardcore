#!/bin/sh
# One-time (re-runnable) setup of an Ubuntu 24.04 host for the Multi Hardcore server.
# Clone the repository to /opt/multi-hardcore first (see README), then run from there:
#   sudo sh /opt/multi-hardcore/deploy/setup-host.sh
# - Docker from the Ubuntu archive (so unattended security updates cover it)
# - opens 25565/tcp (Java) and 19132/tcp+udp (Bedrock, Geyser) in the OS firewall (Oracle Cloud images reject everything except SSH)
# - SSH: keys only, no root login
# - automatic security updates with a reboot at 05:00 when needed
# - 2GB swap as a safety net, timezone Asia/Tokyo
# - prepares data/ and .env in /opt/multi-hardcore and the 6-hourly backup timer
set -eu

APP_DIR=/opt/multi-hardcore
GAME_PORT=25565
BEDROCK_PORT=19132

[ "$(id -u)" -eq 0 ] || { echo "Run as root (sudo)." >&2; exit 1; }
[ -d "$APP_DIR/.git" ] || { echo "Clone the repository to $APP_DIR first (see README)." >&2; exit 1; }

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y docker.io docker-compose-v2 unattended-upgrades iptables-persistent zstd rsync
systemctl enable --now docker

timedatectl set-timezone Asia/Tokyo

# ---- Firewall: allow the game ports, keep everything else as is ----
# allow_port PROTO PORT: accept new connections, both now and in the saved rules
RULES=/etc/iptables/rules.v4
allow_port() {
  rule="-p $1 -m state --state NEW -m $1 --dport $2 -j ACCEPT"
  if [ -f "$RULES" ] && ! grep -q -- "-A INPUT $rule" "$RULES"; then
    # insert right after the SSH rule, i.e. before the final REJECT
    sed -i "/-A INPUT -p tcp -m state --state NEW -m tcp --dport 22 -j ACCEPT/a -A INPUT $rule" "$RULES"
  fi
  # shellcheck disable=SC2086
  if ! iptables -C INPUT $rule 2>/dev/null; then
    SSH_LINE=$(iptables -L INPUT --line-numbers -n | awk '/dpt:22$/ { print $1; exit }')
    # shellcheck disable=SC2086
    iptables -I INPUT "$((${SSH_LINE:-1} + 1))" $rule
  fi
}
allow_port tcp "$GAME_PORT"
allow_port udp "$BEDROCK_PORT"
# Geyser (NetherNet) takes the first connection over TCP on the same port
allow_port tcp "$BEDROCK_PORT"
# Docker manages its own NAT/FORWARD rules at runtime; never save them into rules.v4.
# Load the saved rules first, so Docker's rules are added on top of them at boot.
mkdir -p /etc/systemd/system/docker.service.d
cat >/etc/systemd/system/docker.service.d/10-after-netfilter.conf <<'EOF'
[Unit]
After=netfilter-persistent.service
EOF
systemctl daemon-reload

# ---- SSH: public keys only ----
cat >/etc/ssh/sshd_config.d/60-multi-hardcore.conf <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
PubkeyAuthentication yes
MaxAuthTries 3
X11Forwarding no
EOF
sshd -t
systemctl reload ssh

# ---- Automatic security updates ----
cat >/etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
APT::Periodic::AutocleanInterval "7";
EOF
cat >/etc/apt/apt.conf.d/52multi-hardcore-upgrades <<'EOF'
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "05:00";
Unattended-Upgrade::Remove-Unused-Dependencies "true";
EOF
systemctl enable --now unattended-upgrades

# ---- Cap the system journal (default allows up to 4GB) ----
mkdir -p /etc/systemd/journald.conf.d
cat >/etc/systemd/journald.conf.d/60-multi-hardcore.conf <<'EOF'
[Journal]
SystemMaxUse=500M
EOF
systemctl restart systemd-journald

# ---- Swap (safety net; the Java heap itself is fixed) ----
if ! swapon --show | grep -q /swapfile; then
  [ -f /swapfile ] || { fallocate -l 2G /swapfile; chmod 600 /swapfile; mkswap /swapfile; }
  swapon /swapfile
  grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >>/etc/fstab
fi
echo 'vm.swappiness=10' >/etc/sysctl.d/60-multi-hardcore.conf
sysctl -q --system

# ---- App files ----
# data/ and .env are not tracked by Git: a pull never touches them
mkdir -p "$APP_DIR/data"
chown 1500:1500 "$APP_DIR/data"
chmod 750 "$APP_DIR/data"
if [ ! -f "$APP_DIR/.env" ]; then
  cp "$APP_DIR/.env.example" "$APP_DIR/.env"
fi
chmod 600 "$APP_DIR/.env"

# ---- Backups ----
install -m 644 "$APP_DIR/deploy/mc-backup.service" /etc/systemd/system/mc-backup.service
install -m 644 "$APP_DIR/deploy/mc-backup.timer" /etc/systemd/system/mc-backup.timer
systemctl daemon-reload
systemctl enable --now mc-backup.timer

echo "Host ready. Start the server with: sh $APP_DIR/deploy/deploy.sh"
