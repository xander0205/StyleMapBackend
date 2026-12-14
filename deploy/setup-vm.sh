#!/usr/bin/env bash
# Prepara una VM nueva de Oracle Cloud (Ubuntu 24.04, ARM64 Ampere A1) para StyleMap. Ejecutar UNA vez como el usuario
# inicial "ubuntu" (con sudo):
#   curl -fsSLO https://raw.githubusercontent.com/<usuario>/StyleMapBackend/main/deploy/setup-vm.sh   (o copialo con scp)
#   sudo bash setup-vm.sh            # usuario de despliegue: stylemap (o: sudo bash setup-vm.sh otro_nombre)
# Hace: actualizaciones automaticas de seguridad, Docker Engine + Compose, puertos 80/443 abiertos en el firewall
# interno de Oracle (iptables, persistente), swap de 2 GB, zona horaria de Bogota, usuario sin root en el grupo docker con
# tu misma llave SSH, SSH solo con llave (sin contrasena ni root) y fail2ban. Es idempotente: se puede repetir.
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Ejecuta con sudo: sudo bash setup-vm.sh"; exit 1; }
DEPLOY_USER="${1:-stylemap}"
SRC_USER="${SUDO_USER:-ubuntu}"
export DEBIAN_FRONTEND=noninteractive

echo "== 1/8 Paquetes base y actualizaciones automaticas"
apt-get update -y
apt-get upgrade -y
echo "iptables-persistent iptables-persistent/autosave_v4 boolean true" | debconf-set-selections
echo "iptables-persistent iptables-persistent/autosave_v6 boolean true" | debconf-set-selections
apt-get install -y ca-certificates curl git gnupg unattended-upgrades iptables-persistent netfilter-persistent fail2ban rclone
cat > /etc/apt/apt.conf.d/20auto-upgrades <<'CONF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
APT::Periodic::AutocleanInterval "7";
CONF
systemctl enable --now unattended-upgrades

echo "== 2/8 Docker Engine y Docker Compose (repositorio oficial de Docker)"
if ! command -v docker >/dev/null 2>&1; then
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  . /etc/os-release
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${UBUNTU_CODENAME:-$VERSION_CODENAME} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -y
  apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
# Logs de contenedores acotados (evita llenar el disco)
if [ ! -f /etc/docker/daemon.json ]; then
  echo '{ "log-driver": "json-file", "log-opts": { "max-size": "20m", "max-file": "5" } }' > /etc/docker/daemon.json
fi
systemctl enable --now docker
systemctl restart docker

echo "== 3/8 Firewall interno de Oracle: abrir 80 y 443 (persistente)"
# Las imagenes de Ubuntu de Oracle traen una regla REJECT en INPUT: las nuevas reglas van antes de ella.
for port in 80 443; do
  if ! iptables -C INPUT -p tcp -m state --state NEW --dport "$port" -j ACCEPT 2>/dev/null; then
    pos=$(iptables -L INPUT --line-numbers -n | awk '$2=="REJECT"{print $1; exit}')
    if [ -n "$pos" ]; then
      iptables -I INPUT "$pos" -p tcp -m state --state NEW --dport "$port" -j ACCEPT
    else
      iptables -A INPUT -p tcp -m state --state NEW --dport "$port" -j ACCEPT
    fi
  fi
done
netfilter-persistent save
# Docker administra sus propias cadenas; se reinicia para que las regenere sobre las reglas guardadas.
systemctl restart docker

echo "== 4/8 Swap de 2 GB"
if ! swapon --show | grep -q '/swapfile'; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi
sysctl -w vm.swappiness=10 >/dev/null
echo 'vm.swappiness=10' > /etc/sysctl.d/99-stylemap.conf

echo "== 5/8 Zona horaria America/Bogota (el respaldo de las 02:30 queda en hora local)"
timedatectl set-timezone America/Bogota

echo "== 6/8 Usuario de despliegue '$DEPLOY_USER' (sin root, en el grupo docker)"
if ! id "$DEPLOY_USER" >/dev/null 2>&1; then
  adduser --disabled-password --gecos "StyleMap" "$DEPLOY_USER"
fi
usermod -aG docker "$DEPLOY_USER"
install -d -m 700 -o "$DEPLOY_USER" -g "$DEPLOY_USER" "/home/$DEPLOY_USER/.ssh"
if [ -f "/home/$SRC_USER/.ssh/authorized_keys" ]; then
  cp "/home/$SRC_USER/.ssh/authorized_keys" "/home/$DEPLOY_USER/.ssh/authorized_keys"
  chown "$DEPLOY_USER:$DEPLOY_USER" "/home/$DEPLOY_USER/.ssh/authorized_keys"
  chmod 600 "/home/$DEPLOY_USER/.ssh/authorized_keys"
fi
install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" /opt/stylemap

echo "== 7/8 SSH solo con llave (sin contrasena y sin root)"
[ -s "/home/$DEPLOY_USER/.ssh/authorized_keys" ] || { echo "ERROR: $DEPLOY_USER no tiene llave SSH; no se cambia SSH."; exit 1; }
cat > /etc/ssh/sshd_config.d/99-stylemap.conf <<'CONF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
PubkeyAuthentication yes
CONF
sshd -t
systemctl reload ssh || systemctl reload sshd

echo "== 8/8 fail2ban (bloquea intentos repetidos de SSH)"
systemctl enable --now fail2ban

echo
echo "Listo. Siguiente paso (desde tu equipo):  ssh $DEPLOY_USER@<IP_PUBLICA>"
echo "Luego, como $DEPLOY_USER: clona los repos en /opt/stylemap, crea deploy/.env y ejecuta deploy/deploy.sh"
echo "(guia: StyleMapBackend/docs/despliegue-preproductivo.md)"
