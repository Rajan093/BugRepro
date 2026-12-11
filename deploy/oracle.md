# Deploying the public demo on Oracle Cloud (Always Free)

The demo runs on one Always Free ARM VM. It uses **hosted models only** (the VM has no GPU), visitors'
API keys stay **in their browser**, and only **allowlisted repos** can be built.
Check Oracle's current free-tier terms before you start: signup asks for a card (Always Free isn't charged),
free ARM capacity in a region can run out, and idle instances can be reclaimed.

## 1. Create the VM
1. Oracle Cloud console → **Compute → Instances → Create instance**.
2. Image: **Ubuntu 24.04**. Shape: **VM.Standard.A1.Flex** (Ampere ARM), **4 OCPU, 24 GB RAM** (the Always Free maximum).
3. Add your SSH public key. Create.
4. **Networking → the instance's subnet → Security list → Add ingress rule**: TCP port 80 (and 443 if you add HTTPS) from `0.0.0.0/0`.
5. On the VM, open the same ports in its firewall:
   ```bash
   sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
   sudo netfilter-persistent save
   ```

## 2. Install Docker
```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER && newgrp docker
```

## 3. Run BugRepro in demo mode
```bash
git clone https://github.com/Rajan093/BugRepro.git && cd BugRepro
docker compose -f docker-compose.yml -f docker-compose.demo.yml --profile build-only build runner
docker compose -f docker-compose.yml -f docker-compose.demo.yml up -d --build app
```
The demo override serves the app on port 80 (put Caddy/nginx in front for HTTPS).

Set the allowlist with `BUGREPRO_ALLOWED_REPOS` (comma-separated GitHub URLs) in a `.env` file next to `docker-compose.yml`.

## 4. Check it
- Open `http://<vm-ip>/`, go to **Settings**, paste a DeepSeek / OpenRouter / Anthropic key (kept in your browser only),
  pick a model, and run the demo issue.
- The **Results** page shows the benchmark tables committed in `eval/results/`.

## What differs from the local setup
| | Local | Public demo |
|---|---|---|
| Models | Local 7B (Docker Model Runner) + hosted with keys | Hosted only |
| Embeddings and repo-map helper | Local models | Off (retrieval uses stack trace + names + BM25 + code graph) |
| API keys | Saved in the data volume | Kept in the visitor's browser, sent per run, never stored |
| Repos | Any public GitHub repo | Allowlist + bundled examples |
| Defects4J in the sandbox | Yes (for benchmarks) | No (benchmarks run locally) |
