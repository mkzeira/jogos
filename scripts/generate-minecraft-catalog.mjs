import { createHash } from "node:crypto";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const MINECRAFT_DIR = path.join(ROOT, "minecraft");
const VERSIONS_DIR = path.join(MINECRAFT_DIR, "versions");
const MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
const REPO_BASE = "https://raw.githubusercontent.com/mkzeira/jogos/main/minecraft";
const OBJECT_ID = "1000000001";
const MAX_JAR_BYTES = 100 * 1024 * 1024;
const VERSION_IDS = [
  "26.3",
  "1.21.1",
  "1.20.4",
  "1.18.2",
  "1.16.5",
  "1.12.2",
  "1.8.9",
  "1.7.10",
];

async function getJson(url) {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`${response.status} ${url}`);
  return response.json();
}

function sha1(buffer) {
  return createHash("sha1").update(buffer).digest("hex");
}

function formatSize(bytes) {
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

async function main() {
  const manifest = await getJson(MANIFEST_URL);
  const entries = new Map(manifest.versions.map((version) => [version.id, version]));
  const versions = [];

  for (const id of VERSION_IDS) {
    const entry = entries.get(id);
    if (!entry) throw new Error(`Versão não encontrada: ${id}`);

    const version = await getJson(entry.url);
    const client = version.downloads?.client;
    if (!client?.url || !client?.sha1 || !client.size) {
      throw new Error(`Download do cliente ausente: ${id}`);
    }
    if (client.size > MAX_JAR_BYTES) {
      throw new Error(`Jar excede 100 MB: ${id} (${formatSize(client.size)})`);
    }

    const targetDir = path.join(VERSIONS_DIR, id);
    await mkdir(targetDir, { recursive: true });
    const target = path.join(targetDir, "client.jar");
    let bytes = null;

    try {
      const existing = await readFile(target);
      if (existing.length === client.size && sha1(existing) === client.sha1) {
        bytes = existing;
      }
    } catch {}

    if (!bytes) {
      const response = await fetch(client.url);
      if (!response.ok) throw new Error(`${response.status} ${client.url}`);
      const declared = Number(response.headers.get("content-length") || client.size);
      if (declared > MAX_JAR_BYTES) {
        throw new Error(`Jar excede 100 MB: ${id} (${formatSize(declared)})`);
      }
      bytes = Buffer.from(await response.arrayBuffer());
      if (bytes.length !== client.size || sha1(bytes) !== client.sha1) {
        throw new Error(`Falha na validação do jar: ${id}`);
      }
      await writeFile(target, bytes);
    }

    versions.push({
      id,
      type: entry.type,
      releaseTime: entry.releaseTime,
      url: client.url,
      size: client.size,
      sha1: client.sha1,
      jarPath: `versions/${id}/client.jar`,
      jarUrl: `${REPO_BASE}/versions/${id}/client.jar`,
    });
    console.log(`${id} ${formatSize(client.size)} sha1=ok`);
  }

  await writeFile(
    path.join(MINECRAFT_DIR, "versions.json"),
    `${JSON.stringify(versions, null, 2)}\n`
  );

  const sources = versions.map((version) => ({
    shop: "steam",
    objectId: OBJECT_ID,
    title: `Minecraft Java Edition ${version.id}`,
    fileSize: formatSize(version.size),
    uris: [version.jarUrl],
    uploadDate: version.releaseTime,
  }));

  await writeFile(
    path.join(MINECRAFT_DIR, "download-sources.json"),
    `${JSON.stringify(sources, null, 2)}\n`
  );

  const infoPath = path.join(MINECRAFT_DIR, "catalogo-info.json");
  const info = JSON.parse(await readFile(infoPath, "utf8"));
  info.generatedAt = new Date().toISOString();
  info.counts = { game: 1, version: versions.length };
  await writeFile(infoPath, `${JSON.stringify(info, null, 2)}\n`);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
