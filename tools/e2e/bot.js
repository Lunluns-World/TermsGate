// 用法：node bot.js <名稱> <步驟JSON>
// 步驟：
//   ["wait", "正規表示式", 秒]
//   ["wait_capture", "含括號的正規表示式", "變數名", 秒]
//   ["mark_suggest"]
//   ["wait_suggest", "正規表示式", "變數名", 秒]
//   ["say", "/指令或聊天文字"]
//   ["say_var", "變數名", "lower"|"padded"|"exact"]
//   ["say_mutated_token", "變數名"]
//   ["expect_hud", {"title":"regex","subtitle":"regex","actionBar":"regex","bossBar":"regex","sound":"regex"}, 秒]
//   ["wait_bossbar_gone", 秒]
//   ["expect_no_run_command"]
//   ["never_seen", "正規表示式"]
//   ["absent", "正規表示式", 秒]
//   ["kicked", "正規表示式", 秒]
//   ["emit", "標記文字"]
//   ["sleep", 秒]
//   ["quit"]
const mineflayer = require('mineflayer');
const [name, stepsJson] = process.argv.slice(2);
if (!name || !stepsJson) {
  console.error('用法: node bot.js <名稱> <步驟JSON>');
  process.exit(2);
}
const steps = JSON.parse(stepsJson);
const port = Number(process.env.E2E_PORT || 25599);
const version = process.env.E2E_MC_VERSION || '1.21.8';
const start = Date.now();
const t = () => ((Date.now() - start) / 1000).toFixed(1).padStart(5);
const log = (...a) => console.log(`[${t()}] ${name}:`, ...a);

const bot = mineflayer.createBot({
  host: '127.0.0.1',
  port,
  username: name,
  version,
  auth: 'offline',
});

const allMessages = [];
let chatCursor = 0;
const suggestCommands = [];
let suggestCursor = 0;
const runCommands = [];
const vars = Object.create(null);

const hud = {
  titles: [],
  subtitles: [],
  actionBars: [],
  bossBars: new Map(), // uuid -> titleText
  deletedBossBars: new Set(),
  sounds: [],
};

let kickReason = null;
let waiter = null;
let finished = false;
let passed = false;
let failed = false;
let expectedQuit = false;
let started = false;
let currentStepIndex = 0;

function extractPlainText(node) {
  if (node == null) return '';
  if (typeof node === 'string' || typeof node === 'number' || typeof node === 'boolean') {
    return String(node);
  }
  if (Array.isArray(node)) {
    return node.map(extractPlainText).join('');
  }
  if (typeof node === 'object') {
    // 支援 Prismarine NBT tag ({ type, value }) 與標準 JSON Text Component
    if ('type' in node && 'value' in node && Object.keys(node).length === 2) {
      return extractPlainText(node.value);
    }
    let out = '';
    if (typeof node.text === 'string') out += node.text;
    else if (node.text && typeof node.text === 'object') out += extractPlainText(node.text);
    if (typeof node.value === 'string' && !('text' in node)) out += node.value;
    if (Array.isArray(node.extra)) out += node.extra.map(extractPlainText).join('');
    else if (node.extra && typeof node.extra === 'object') out += extractPlainText(node.extra);
    if (Array.isArray(node.with)) out += node.with.map(extractPlainText).join(' ');
    return out;
  }
  return '';
}

function extractClickEvents(node) {
  if (!node || typeof node !== 'object') return;
  const ce = node.clickEvent || node.click_event;
  if (ce && typeof ce === 'object') {
    const action = ce.action;
    const val = ce.value ?? ce.command ?? ce.url ?? '';
    if (action === 'suggest_command' && typeof val === 'string') {
      suggestCommands.push(val);
    } else if (action === 'run_command') {
      runCommands.push(String(val));
    }
  }
  if (Array.isArray(node.extra)) {
    for (const child of node.extra) extractClickEvents(child);
  }
  if (Array.isArray(node.with)) {
    for (const child of node.with) extractClickEvents(child);
  }
}

function extractSoundName(pkt) {
  if (!pkt || typeof pkt !== 'object') return '';
  if (typeof pkt.soundName === 'string') return pkt.soundName;
  if (pkt.sound && typeof pkt.sound === 'object') {
    if (typeof pkt.sound.soundName === 'string') return pkt.sound.soundName;
    if (pkt.sound.data && typeof pkt.sound.data.soundName === 'string') return pkt.sound.data.soundName;
    if (typeof pkt.sound.value === 'string') return pkt.sound.value;
  }
  if (typeof pkt.soundId === 'number') return `id:${pkt.soundId}`;
  return JSON.stringify(pkt);
}

function matchList(list, matcher) {
  if (!matcher) return true;
  if (matcher === true) return list.length > 0;
  const re = new RegExp(matcher);
  return list.some((item) => re.test(item));
}

function check() {
  if (!waiter) return;
  if (waiter.kind === 'kick') {
    if (kickReason !== null) {
      const resolve = waiter.resolve;
      const reject = waiter.reject;
      const re = waiter.re;
      waiter = null;
      if (re.test(kickReason)) resolve();
      else reject(new Error(`踢出理由不符預期 /${re.source}/，實際為：${kickReason}`));
    }
    return;
  }
  if (waiter.kind === 'chat') {
    for (let i = chatCursor; i < allMessages.length; i++) {
      const m = allMessages[i].match(waiter.re);
      if (m) {
        chatCursor = i + 1;
        const resolve = waiter.resolve;
        waiter = null;
        resolve(m);
        return;
      }
    }
    return;
  }
  if (waiter.kind === 'suggest') {
    for (let i = suggestCursor; i < suggestCommands.length; i++) {
      const cmd = suggestCommands[i];
      const m = cmd.match(waiter.re);
      if (m) {
        suggestCursor = i + 1;
        const resolve = waiter.resolve;
        waiter = null;
        resolve(m[1] !== undefined ? m[1] : cmd);
        return;
      }
    }
    return;
  }
  if (waiter.kind === 'predicate') {
    if (waiter.test()) {
      const resolve = waiter.resolve;
      waiter = null;
      resolve();
    }
  }
}

bot.on('messagestr', (msg, position) => {
  if (position === 'game_info') {
    if (msg && msg.trim().length > 0) {
      hud.actionBars.push(msg);
      log('ACTIONBAR', JSON.stringify(msg));
      check();
    }
    return;
  }
  log('MSG', JSON.stringify(msg));
  allMessages.push(msg);
  check();
});

// 單一來源走訪原始 JSON 元件樹，避免 message + messagestr 重複擷取 clickEvent
bot.on('message', (jsonMsg, position) => {
  if (position !== 'game_info' && jsonMsg) {
    const raw = (jsonMsg.json && typeof jsonMsg.json === 'object') ? jsonMsg.json : jsonMsg;
    extractClickEvents(raw);
    check();
  }
});

bot._client.on('set_title_text', (pkt) => {
  const text = extractPlainText(pkt.text ?? pkt).trim();
  if (text.length > 0) {
    hud.titles.push(text);
    log('TITLE', JSON.stringify(text));
    check();
  }
});

bot._client.on('set_title_subtitle', (pkt) => {
  const text = extractPlainText(pkt.text ?? pkt).trim();
  if (text.length > 0) {
    hud.subtitles.push(text);
    log('SUBTITLE', JSON.stringify(text));
    check();
  }
});

bot._client.on('action_bar', (pkt) => {
  const text = extractPlainText(pkt.text ?? pkt).trim();
  if (text.length > 0) {
    hud.actionBars.push(text);
    log('PKT_ACTIONBAR', JSON.stringify(text));
    check();
  }
});

bot.on('bossBarCreated', (bar) => {
  const text = bar.title ? bar.title.toString() : '';
  hud.bossBars.set(bar.entityUUID, text);
  hud.deletedBossBars.delete(bar.entityUUID);
  log('BOSSBAR_CREATE', bar.entityUUID, JSON.stringify(text), bar.health);
  check();
});

bot.on('bossBarDeleted', (bar) => {
  hud.bossBars.delete(bar.entityUUID);
  hud.deletedBossBars.add(bar.entityUUID);
  log('BOSSBAR_DELETE', bar.entityUUID);
  check();
});

// Velocity 4.3.1 的 Sound.Emitter.self() 走 entity_sound_effect 封包
for (const pktName of ['entity_sound_effect', 'sound_effect', 'named_sound_effect']) {
  bot._client.on(pktName, (pkt) => {
    const soundName = extractSoundName(pkt);
    if (soundName) {
      hud.sounds.push(soundName);
      log('SOUND', pktName, soundName);
      check();
    }
  });
}

bot.on('kicked', (reason) => {
  let text = '';
  if (typeof reason === 'string') {
    try {
      const parsed = JSON.parse(reason);
      text = extractPlainText(parsed) || reason;
    } catch {
      text = reason;
    }
  } else {
    text = extractPlainText(reason) || JSON.stringify(reason);
  }
  kickReason = text;
  log('KICKED', JSON.stringify(text));
  check();
});

bot.on('error', (e) => log('ERROR', e.message));

function hasUpcomingKickStep() {
  return steps.slice(currentStepIndex).some((s) => Array.isArray(s) && s[0] === 'kicked');
}

function done(code) {
  if (!finished) {
    finished = true;
    const exitCode = code !== undefined ? code : (passed && !failed ? 0 : 1);
    process.exit(exitCode);
  }
}

bot.on('end', () => {
  log('END');
  if (passed || expectedQuit) {
    done(failed ? 1 : 0);
    return;
  }
  if (waiter && waiter.kind === 'kick') {
    if (kickReason === null) {
      const reject = waiter.reject;
      waiter = null;
      reject(new Error('連線在收到踢出理由前就中斷'));
    }
    return;
  }
  if (kickReason !== null && hasUpcomingKickStep()) {
    return;
  }
  failed = true;
  log('FAIL 非預期斷線（步驟尚未全部完成）', kickReason ? `kick=${kickReason}` : '');
  done(1);
});

function waitFor(kind, re, secs) {
  return new Promise((resolve, reject) => {
    const own = { kind, re: new RegExp(re), resolve, reject };
    waiter = own;
    check();
    setTimeout(() => {
      if (waiter === own) {
        waiter = null;
        reject(new Error(`逾時等待 ${kind} /${re}/`));
      }
    }, secs * 1000);
  });
}

function waitPredicate(label, test, secs) {
  return new Promise((resolve, reject) => {
    const own = { kind: 'predicate', test, resolve, reject };
    waiter = own;
    check();
    setTimeout(() => {
      if (waiter === own) {
        waiter = null;
        reject(new Error(`逾時等待條件：${label}`));
      }
    }, secs * 1000);
  });
}

async function runSteps() {
  if (started) return;
  started = true;
  try {
    let trackedBossBarIds = [];
    for (let i = 0; i < steps.length; i++) {
      currentStepIndex = i;
      const s = steps[i];
      if (!Array.isArray(s) || s.length === 0) {
        throw new Error(`無效步驟格式：${JSON.stringify(s)}`);
      }
      const op = s[0];
      if (op === 'wait') {
        await waitFor('chat', s[1], s[2] ?? 15);
        log('OK wait', s[1]);
      } else if (op === 'wait_capture') {
        const match = await waitFor('chat', s[1], s[3] ?? 15);
        if (!match || match[1] === undefined) {
          throw new Error(`wait_capture /${s[1]}/ 沒有擷取群組 1`);
        }
        vars[s[2]] = match[1];
        log('OK wait_capture', s[2], '=', JSON.stringify(vars[s[2]]));
      } else if (op === 'mark_suggest') {
        suggestCursor = suggestCommands.length;
        log('OK mark_suggest', suggestCursor);
      } else if (op === 'wait_suggest') {
        const captured = await waitFor('suggest', s[1], s[3] ?? 15);
        if (s[2]) vars[s[2]] = captured;
        log('OK wait_suggest', s[2] || '', '=', JSON.stringify(captured));
      } else if (op === 'kicked') {
        await waitFor('kick', s[1], s[2] ?? 15);
        log('OK kicked', s[1]);
      } else if (op === 'say') {
        log('SAY', s[1]);
        bot.chat(s[1]);
      } else if (op === 'say_var') {
        const raw = vars[s[1]];
        if (raw === undefined) throw new Error(`變數 ${s[1]} 不存在`);
        let text = raw;
        if (s[2] === 'lower') text = raw.toLowerCase();
        else if (s[2] === 'padded') text = `  ${raw.toLowerCase()}  `;
        log('SAY_VAR', s[1], JSON.stringify(text));
        bot.chat(text);
      } else if (op === 'say_mutated_token') {
        const raw = vars[s[1]];
        if (raw === undefined) throw new Error(`變數 ${s[1]} 不存在`);
        const mutated = raw.replace(/([0-9a-f]{8})$/, (tok) => (tok[0] === '0' ? '1' : '0') + tok.slice(1));
        if (mutated === raw) throw new Error(`無法變造 token：${raw}`);
        log('SAY_MUTATED', JSON.stringify(mutated));
        bot.chat(mutated);
      } else if (op === 'expect_hud') {
        const req = s[1] || {};
        const secs = s[2] ?? 10;
        await waitPredicate(
          `HUD ${JSON.stringify(req)}`,
          () => matchList(hud.titles, req.title)
            && matchList(hud.subtitles, req.subtitle)
            && matchList(hud.actionBars, req.actionBar)
            && matchList([...hud.bossBars.values()], req.bossBar)
            && matchList(hud.sounds, req.sound),
          secs,
        );
        if (req.bossBar) {
          const bbRe = req.bossBar === true ? null : new RegExp(req.bossBar);
          trackedBossBarIds = [...hud.bossBars.entries()]
            .filter(([, text]) => !bbRe || bbRe.test(text))
            .map(([id]) => id);
        }
        log('OK expect_hud', JSON.stringify({
          titles: hud.titles.length,
          subtitles: hud.subtitles.length,
          actionBars: hud.actionBars.length,
          bossBars: trackedBossBarIds.length,
          sounds: hud.sounds.slice(-3),
        }));
      } else if (op === 'wait_bossbar_gone') {
        await waitPredicate(
          'BossBar 清除',
          () => {
            if (trackedBossBarIds.length > 0) {
              return trackedBossBarIds.every((id) => hud.deletedBossBars.has(id) && !hud.bossBars.has(id));
            }
            return hud.deletedBossBars.size > 0 && hud.bossBars.size === 0;
          },
          s[1] ?? 15,
        );
        log('OK wait_bossbar_gone');
      } else if (op === 'expect_no_run_command') {
        if (runCommands.length > 0) {
          throw new Error(`偵測到禁止使用的 run_command：${JSON.stringify(runCommands)}`);
        }
        log('OK expect_no_run_command');
      } else if (op === 'never_seen') {
        const re = new RegExp(s[1]);
        const hit = allMessages.find((m) => re.test(m));
        if (hit !== undefined) {
          throw new Error(`歷史訊息不應出現 /${s[1]}/，但出現了：${hit}`);
        }
        log('OK never_seen', s[1]);
      } else if (op === 'emit') {
        log('MARKER', s[1]);
      } else if (op === 'sleep') {
        await new Promise((r) => setTimeout(r, s[1] * 1000));
      } else if (op === 'quit') {
        expectedQuit = true;
        if (i === steps.length - 1) {
          passed = true;
          log('PASS');
        }
        bot.quit();
      } else if (op === 'absent') {
        const fromIndex = allMessages.length;
        await new Promise((r) => setTimeout(r, (s[2] ?? 5) * 1000));
        const hit = allMessages.slice(fromIndex).find((m) => new RegExp(s[1]).test(m));
        if (hit !== undefined) {
          throw new Error(`不應出現 /${s[1]}/，但出現了：${hit}`);
        }
        log('OK absent', s[1]);
      } else {
        throw new Error(`未知步驟類型：${op}`);
      }
    }
    if (!passed) {
      passed = true;
      log('PASS');
    }
  } catch (e) {
    failed = true;
    log('FAIL', e.message);
  }
  setTimeout(() => {
    expectedQuit = true;
    bot.end();
    done();
  }, 400);
}

// 若第一步即為 kicked（例如 fail_open=false 登入前拒絕），不可等待 login 事件（永不觸發）
if (Array.isArray(steps) && steps.length > 0 && Array.isArray(steps[0]) && steps[0][0] === 'kicked') {
  runSteps();
} else {
  bot.once('login', () => {
    log('LOGIN');
    runSteps();
  });
}

setTimeout(() => {
  log('FAIL 整體逾時');
  failed = true;
  done(1);
}, 180000);
