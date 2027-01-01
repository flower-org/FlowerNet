# How to deploy on DigitalOcean

1. Create -> droplet

2. Choose an image -> Solutions -> Docker

3. Choose a Droplet Plan -> Regular with 25 GB SSD

4. SSH key:
e.g.
```
ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQC34DSWeROdlDjFIPBF7UML4HdxRTak5oVt3KWJvykgAHCpLLeDupRO4TAzpp35jX6CGprAgjGNzNrKXbiS5y95givuqNYagwy0E1ee4/CxVhq7SRVlDuPDKBYM1EANFxkidoYtE1xppibHUuOSc08SiLeDoFxvNf3IddRMLJoFPEOt82SyWWTF1abA8s7298HMJdDWF6+2iu8e6MeLmGx1dFzyEDVxQDrI6kCO0Z5bBrN64gBTRRrY0hIVXZkA8uuFmM2nku5kBzrvYe3x+5+QEORY0CNCqatUzcVzZeCnmG7JDnz5hw9oqS9IdA4zaN/x4DFAVTaXjnb/7+gPRloX
```

5. Startup script:
```
#!/bin/bash
docker run -d \
    --restart unless-stopped \
    -p 8443:8443 \
    docker.io/johnamirov83/socks5s:cae91e3cb01065506d4c18560729b599a6e014d3
```

6. Fix SSH works but TCP 8443 appears filtered

On the affected droplet, Docker published TCP 8443 and the application was
listening inside the container. SSH reached the host directly. Docker forwarded
incoming IPv4 traffic to `172.17.0.2:8443`, where the forwarding rules applied.
The [DOCKER-USER chain](https://docs.docker.com/engine/network/firewall-iptables/)
checked an empty `ufw-user-forward` chain, then sent new connections to
`ufw-docker-logging-deny`. The port mapping and DROP counters each recorded
eight packets. Docker’s accept rule recorded zero.

### Confirm the cause

Run these commands as root on the droplet. Compare the packet counters
before and after a connection attempt from an intended client.

```sh
docker ps --filter publish=8443
ss -lntp 'sport = :8443'
iptables -t nat -nvL DOCKER
iptables -nvL DOCKER-USER
iptables -nvL ufw-user-forward
iptables -nvL ufw-docker-logging-deny
```

The DROP counter covers multiple ports. Check that it increases alongside
the mapping for 8443. If the mapping counter stays unchanged, check the
DigitalOcean Cloud Firewall and the client’s network first.

### Allow an intended client

For this UFW configuration, use a forwarding rule. A plain `ufw allow 8443/tcp`
applies to host input. Use the current container address from the NAT rule
and replace the example source with the client’s public IPv4 address or CIDR.

```sh
ufw route allow proto tcp from 203.0.113.10 to 172.17.0.2 port 8443
ufw status numbered
```

Use `from any` only if the proxy is intended for public access and access
controls are in place. This fix was proposed during diagnosis and has not
been tested on the droplet. After applying it, retry from the allowed client.
If the container is recreated, check its address and remove any stale rule
before allowing the new address.



P.S. to see startup script:
cat /var/lib/cloud/data/user-data.txt
# or
cat /var/lib/cloud/instance/user-data.txt

