import { createServer } from 'node:http';

// Local acceptance fixture for the platform's OpenAI-compatible adapter.
const host = process.env.MOCK_MODEL_HOST || '0.0.0.0';
const port = Number(process.env.MOCK_MODEL_PORT || 8091);
const chatModel = process.env.MOCK_CHAT_MODEL || 'fixture-chat';
const embeddingModel = process.env.MOCK_EMBEDDING_MODEL || 'fixture-embed';

function respond(res, status, result) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(result));
}

function embedding(text) {
  const vector = Array(32).fill(0);
  const chars = Array.from(text.toLowerCase());
  for (let i = 0; i < chars.length; i++) {
    const key = Math.imul(chars[i].codePointAt(0), 31) + (chars[i + 1]?.codePointAt(0) || 0);
    vector[(key >>> 0) % vector.length] += 1;
  }
  return vector;
}

function error(res, message, status = 400) {
  return respond(res, status, { error: { message } });
}

createServer(async (req, res) => {
  if (req.method === 'GET' && req.url === '/health') return respond(res, 200, { status: 'ready', fixture: true });
  if (req.method !== 'POST' || !['/v1/embeddings', '/v1/chat/completions'].includes(req.url)) {
    return error(res, 'Unknown fixture endpoint', 404);
  }
  if (!req.headers['content-type']?.toLowerCase().startsWith('application/json')) {
    return error(res, 'Expected application/json', 415);
  }
  let bytes = 0;
  const chunks = [];
  for await (const chunk of req) {
    bytes += chunk.length;
    if (bytes > 512_000) return error(res, 'Fixture payload too large', 413);
    chunks.push(chunk);
  }
  let body;
  try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
  catch { return error(res, 'Malformed JSON'); }
  if (!body || typeof body !== 'object') return error(res, 'Expected a JSON object');

  if (req.url === '/v1/embeddings') {
    if (body.model !== embeddingModel || !Array.isArray(body.input) || !body.input.length || body.input.length > 24
      || body.input.some((text) => typeof text !== 'string' || !text.trim())) {
      return error(res, 'Expected the fixture embedding model and 1–24 nonempty inputs');
    }
    return respond(res, 200, { model: embeddingModel, data: body.input.map((text, index) => ({ index, embedding: embedding(text) })) });
  }

  const messages = body.messages;
  if (body.model !== chatModel || !Array.isArray(messages) || messages.length !== 2
    || messages[0]?.role !== 'system' || !messages[0]?.content?.trim?.()
    || messages[1]?.role !== 'user' || !messages[1]?.content?.trim?.()) {
    return error(res, 'Expected the fixture chat model and system/user messages');
  }
  let context;
  try { context = JSON.parse(messages[1].content); }
  catch { return error(res, 'Fixture expects a JSON question and source context'); }
  if (typeof context?.question !== 'string' || !Array.isArray(context.citations)) {
    return error(res, 'Invalid fixture question or citations');
  }
  const facts = ['本地模型接口验收'];
  if (typeof context.metrics?.total === 'number') facts.push(`统计共 ${context.metrics.total} 张异常单。`);
  if (context.citations.length) facts.push(`已收到 ${context.citations.length} 条可引用来源 [1]。`);
  return respond(res, 200, { model: chatModel, choices: [{ message: { role: 'assistant', content: facts.join('。') } }] });
}).listen(port, host, () => console.log(`Local model fixture ready at http://${host}:${port}/health`));
