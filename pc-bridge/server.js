'use strict';

const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFile } = require('child_process');

const PORT = 631;
const PRINTER_NAME = process.env.PRINTER_NAME || 'Canon G2000 series Printer';
const DEBUG_LOG_PATH = path.join(__dirname, 'mobile-debug.log');

function mapMediaToPaper(media) {
  const m = String(media || '').toLowerCase();
  if (m.includes('letter')) return 'Letter';
  if (m.includes('legal')) return 'Legal';
  if (m.includes('4x6')) return '4x6';
  if (m.includes('5x7')) return '5x7';
  return 'A4';
}

function parseIppPrintJob(buf) {
  // IPP/1.x header is 8 bytes: verMaj(1) verMin(1) opId(2) reqId(4)
  if (buf.length < 9) return { reqId: 1, mime: 'application/pdf', copies: 1, grayscale: false, paperSize: 'A4', payload: buf };
  const reqId = buf.readInt32BE(4);
  let i = 8;
  let mime = 'application/pdf';
  let copies = 1;
  let grayscale = false;
  let paperSize = 'A4';

  while (i < buf.length) {
    const tag = buf[i++];
    if (tag === 0x03) break; // end-of-attributes-tag
    if (tag <= 0x0f) continue; // delimiter group tag (0x01 operation, 0x02 job)
    if (i + 2 > buf.length) break;
    const nameLen = buf.readUInt16BE(i); i += 2;
    if (i + nameLen + 2 > buf.length) break;
    const name = buf.slice(i, i + nameLen).toString('utf8'); i += nameLen;
    const valLen = buf.readUInt16BE(i); i += 2;
    if (i + valLen > buf.length) break;
    const valBuf = buf.slice(i, i + valLen); i += valLen;

    if (name === 'document-format') mime = valBuf.toString('utf8');
    else if (name === 'copies' && valLen === 4) copies = Math.max(1, valBuf.readInt32BE(0));
    else if (name === 'print-color-mode' && valBuf.toString('utf8') === 'monochrome') grayscale = true;
    else if (name === 'media') paperSize = mapMediaToPaper(valBuf.toString('utf8'));
  }

  return { reqId, mime, copies, grayscale, paperSize, payload: buf.slice(i) };
}

function buildIppOkResponse(reqId) {
  // IPP/1.1 successful-ok (0x0000)
  const out = Buffer.alloc(9);
  out[0] = 0x01; out[1] = 0x01;
  out.writeUInt16BE(0x0000, 2);
  out.writeInt32BE(reqId || 1, 4);
  out[8] = 0x03;
  return out;
}

function printOnWindows(filePath, copies, grayscale, paperSize) {
  return new Promise((resolve, reject) => {
    const script = path.join(__dirname, 'print-win.ps1');
    const args = [
      '-NoProfile',
      '-ExecutionPolicy', 'Bypass',
      '-File', script,
      '-FilePath', filePath,
      '-PrinterName', PRINTER_NAME,
      '-Copies', String(copies),
      '-PaperSize', String(paperSize || 'A4'),
    ];
    if (grayscale) args.push('-Grayscale');
    execFile(
      'powershell.exe',
      args,
      { timeout: 60000 },
      (err, stdout, stderr) => {
        if (err) reject(new Error(stderr || err.message));
        else resolve(stdout.trim());
      }
    );
  });
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/') {
    res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end(`CleanPrint PC Bridge ready -> ${PRINTER_NAME}\nIPP endpoint: http://<PC-IP>:${PORT}/ipp/print\n`);
    return;
  }

  if (req.method === 'POST' && req.url === '/debug-log') {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const text = Buffer.concat(chunks).toString('utf8').trim();
      const line = `[${new Date().toISOString()}] ${text}\n`;
      fs.appendFile(DEBUG_LOG_PATH, line, () => {});
      console.log(`[MOBILE] ${text}`);
      res.writeHead(200, { 'Content-Type': 'text/plain' });
      res.end('ok');
    });
    return;
  }

  if (req.method !== 'POST') {
    res.writeHead(404);
    res.end();
    return;
  }

  const chunks = [];
  req.on('data', (c) => chunks.push(c));
  req.on('end', async () => {
    const body = Buffer.concat(chunks);
    const job = parseIppPrintJob(body);
    const ext = job.mime.includes('jpeg') ? '.jpg'
      : job.mime.includes('png') ? '.png'
      : '.pdf';
    const tmpFile = path.join(os.tmpdir(), `cleanprint_${Date.now()}${ext}`);

    try {
      fs.writeFileSync(tmpFile, job.payload);
      console.log(`[${new Date().toLocaleTimeString()}] Job: ${job.mime}, ${job.payload.length} bytes, copies=${job.copies}, bw=${job.grayscale}, paper=${job.paperSize}`);
      const msg = await printOnWindows(tmpFile, job.copies, job.grayscale, job.paperSize);
      console.log(`Printed -> ${msg}`);
      const ippOk = buildIppOkResponse(job.reqId);
      res.writeHead(200, { 'Content-Type': 'application/ipp', 'Content-Length': ippOk.length });
      res.end(ippOk);
    } catch (err) {
      console.error('Print error:', err.message);
      res.writeHead(500, { 'Content-Type': 'text/plain' });
      res.end(err.message);
    } finally {
      setTimeout(() => { try { fs.unlinkSync(tmpFile); } catch {} }, 15000);
    }
  });
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`CleanPrint IPP Bridge listening on port ${PORT} -> "${PRINTER_NAME}"`);
  const nets = os.networkInterfaces();
  for (const name of Object.keys(nets)) {
    for (const net of nets[name] || []) {
      if (net.family === 'IPv4' && !net.internal) {
        console.log(`  Phone CleanPrint -> Add IP: ${net.address}  Port: ${PORT}`);
      }
    }
  }
});
