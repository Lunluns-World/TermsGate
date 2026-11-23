// 用法：node bot.js <名稱> <步驟JSON>
// 步驟：["wait", "正規表示式", 秒] 等待訊息；["say", "/指令"]；["sleep", 秒]；["kicked", "正規表示式", 秒]；["quit"]
const mineflayer = require('mineflayer');
const [name, stepsJson] = process.argv.slice(2);
const steps = JSON.parse(stepsJson);
const start = Date.now();
const t = () => ((Date.now() - start) / 1000).toFixed(1).padStart(5);
const log = (...a) => console.log(`[${t()}] ${name}:`, ...a);
const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25599, username: name, version: '1.21.8', auth: 'offline' });
const seen = [];
let kickReason = null;
let waiter = null;
function check() {
  if (!waiter) return;
  const { re, kick, resolve } = waiter;
  if (kick) { if (kickReason !== null && re.test(kickReason)) { waiter = null; resolve(); } return; }
  const i = seen.findIndex(m => re.test(m));
  if (i >= 0) { seen.splice(0, i + 1); waiter = null; resolve(); }
}
bot.on('messagestr', (msg) => { log('MSG', JSON.stringify(msg)); seen.push(msg); check(); });
bot.on('kicked', (reason) => {
  let text = reason;
  try { text = typeof reason === 'string' ? reason : JSON.stringify(reason); } catch (e) {}
  kickReason = text; log('KICKED', text); check();
});
bot.on('error', (e) => log('ERROR', e.message));
bot.on('end', () => { log('END'); if (!waiter || !waiter.kick) done(); });
let finished = false;
function done(code) { if (!finished) { finished = true; process.exit(code ?? (failed ? 1 : 0)); } }
let failed = false;
function waitFor(re, secs, kick) {
  return new Promise((resolve, reject) => {
    const own = { re: new RegExp(re), kick, resolve };
    waiter = own;
    check();
    // 只清除自己的 waiter，避免前一個步驟的計時器誤殺後面的步驟
    setTimeout(() => { if (waiter === own) { waiter = null; reject(new Error(`逾時等待 ${kick ? '踢出' : '訊息'} /${re}/`)); } }, secs * 1000);
  });
}
bot.once('login', async () => {
  log('LOGIN');
  try {
    for (const s of steps) {
      if (s[0] === 'wait') { await waitFor(s[1], s[2] ?? 15, false); log('OK wait', s[1]); }
      else if (s[0] === 'kicked') { await waitFor(s[1], s[2] ?? 15, true); log('OK kicked', s[1]); }
      else if (s[0] === 'say') { log('SAY', s[1]); bot.chat(s[1]); }
      else if (s[0] === 'sleep') { await new Promise(r => setTimeout(r, s[1] * 1000)); }
      else if (s[0] === 'quit') { bot.quit(); }
      else if (s[0] === 'absent') {
        await new Promise(r => setTimeout(r, s[2] * 1000));
        if (seen.some(m => new RegExp(s[1]).test(m))) throw new Error(`不應出現 /${s[1]}/`);
        log('OK absent', s[1]);
      }
    }
    log('PASS');
  } catch (e) { failed = true; log('FAIL', e.message); }
  setTimeout(() => { bot.end(); done(); }, 500);
});
setTimeout(() => { log('FAIL 整體逾時'); failed = true; done(1); }, 300000);
