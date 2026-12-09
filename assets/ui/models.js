/* 模型注册表：各渠道支持识图的模型（ID 取自 dsh-xdpool vendor/channel-pack/pack.js） */
(function (G) {
  'use strict';

  var LIST = [
    /* WorkBuddy 国内版 / CodeBuddy（buddy） */
    { id: 'hy4flash',            name: '混元 4 Flash',        ch: 'buddy', free: true,  note: 'buddy · 免费额度' },
    { id: 'hy4std',              name: '混元 4 标准',         ch: 'buddy', free: false, note: 'buddy' },
    { id: 'minimax-m3.1-flash',  name: 'MiniMax M3.1 Flash', ch: 'buddy', free: false, note: 'buddy' },
    { id: 'minimax-m3',          name: 'MiniMax M3',         ch: 'buddy', free: false, note: 'buddy' },
    { id: 'deepseek-v4.1-flash', name: 'DeepSeek V4.1 Flash',ch: 'buddy', free: false, note: 'buddy' },
    { id: 'glm-5.3',             name: 'GLM 5.3',            ch: 'buddy', free: false, note: 'buddy' },
    { id: 'kimi-k3',             name: 'Kimi K3',            ch: 'buddy', free: false, note: 'buddy' },
    { id: 'kimi-k2.6',           name: 'Kimi K2.6',          ch: 'buddy', free: false, note: 'buddy' },
    { id: 'gemini-3.5-flash',    name: 'Gemini 3.5 Flash',   ch: 'buddy', free: false, note: 'buddy' },
    { id: 'gpt-5.3-codex',       name: 'GPT 5.3 Codex',      ch: 'buddy', free: false, note: 'buddy' },

    /* WorkBuddy 国际版（workbuddy） */
    { id: 'fast-model',          name: 'WB 国际 · Fast',     ch: 'workbuddy', free: false, note: 'workbuddy' },
    { id: 'balanced-model',      name: 'WB 国际 · Balanced', ch: 'workbuddy', free: false, note: 'workbuddy' },
    { id: 'primary-model',       name: 'WB 国际 · Primary',  ch: 'workbuddy', free: false, note: 'workbuddy' },

    /* Qoder 国际版 / 中国版 */
    { id: 'auto',                name: 'Qoder · Auto',       ch: 'qoder', free: false, note: 'qoder / qodercn' },
    { id: 'ultimate',            name: 'Qoder · Ultimate',   ch: 'qoder', free: false, note: 'qoder / qodercn' },
    { id: 'gmodel',              name: 'Qoder · GLM 5.3',    ch: 'qoder', free: false, note: 'qoder / qodercn' },
    { id: 'dfmodel',             name: 'Qoder · DeepSeek',   ch: 'qoder', free: false, note: 'qoder / qodercn' },
    { id: 'mmodel',              name: 'Qoder · MiniMax M3', ch: 'qoder', free: false, note: 'qoder / qodercn' },

    /* MiniMax 官方（设备码登录）· 只保留 xdpool 标注 supportsImage:true 的真实模型
       M2.7 / M2.7-highspeed 不支持图片输入且已下线，故不列出。 */
    { id: 'MiniMax-M3.1-Flash-Preview',name: 'MiniMax M3.1 Flash',  ch: 'minimax', free: false, note: 'minimax 官方 · 识图' },
    { id: 'MiniMax-M3',                name: 'MiniMax M3',          ch: 'minimax', free: false, note: 'minimax 官方 · 识图' }
  ];

  var DEPTH = [
    { id: 'fast',   name: '快速', desc: '少轮次，先给结论' },
    { id: 'normal', name: '标准', desc: '平衡速度与精度' },
    { id: 'deep',   name: '深入', desc: '多轮交叉验证' }
  ];

  G.Models = { list: LIST, depth: DEPTH };
})(window);
