import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { test } from "node:test";
import { personalModel } from "./personal-model.mjs";

const ROOT = "/personal-model/v1/";
const READ = "R".repeat(43);
const WRITE = "W".repeat(43);

test("one private, checksum-verified model and its manifest are published together", async () => {
    let entry;
    const env = {
        PERSONAL_DOWNLOAD_KEY: READ,
        PERSONAL_PUBLISH_KEY: WRITE,
        PERSONAL_MODELS: {
            async put(key, bytes, { metadata }) {
                assert.equal(key, "current");
                entry = { bytes, metadata };
            },
            async getWithMetadata() {
                return entry
                    ? { value: new Blob([entry.bytes]).stream(), metadata: entry.metadata }
                    : { value: null, metadata: null };
            },
        },
    };
    const request = (name, key, method = "GET", body) => {
        const path = ROOT + name;
        const headers = key ? { Authorization: "Bearer " + key } : {};
        if (body) headers["Content-Length"] = String(body.length);
        return personalModel(new Request("https://example.com" + path, { method, headers, body }), env, path);
    };
    const fixture = Buffer.alloc(512);
    fixture.write("GGUF");
    const sha = createHash("sha256").update(fixture).digest("hex");
    const name = sha + ".gguf";
    assert.equal((await request("manifest.json")).status, 401);
    assert.equal((await request("manifest.json", READ)).status, 404);
    assert.equal((await request(name, READ, "PUT", fixture)).status, 401);
    assert.equal((await request("0".repeat(64) + ".gguf", WRITE, "PUT", fixture)).status, 422);
    const receipt = await request(name, WRITE, "PUT", fixture);
    assert.equal(receipt.status, 201);
    const manifest = await (await request("manifest.json", READ)).json();
    assert.deepEqual(manifest, await receipt.json());
    assert.equal(manifest.sha256, sha);
    const model = await request(name, READ);
    assert.equal(model.headers.get("Cache-Control"), "private, no-store");
    assert.deepEqual(Buffer.from(await model.arrayBuffer()), fixture);
    assert.equal((await request(name)).status, 401);
    assert.equal((await request(name, READ, "HEAD")).headers.get("Content-Length"), "512");
});
