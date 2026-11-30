const { createApp } = Vue;

async function api(method, url, body) {
  const opt = { method, headers: { 'X-KBackup': '1' } };
  if (body !== undefined) { opt.headers['Content-Type'] = 'application/json'; opt.body = JSON.stringify(body); }
  const r = await fetch(url, opt);
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.error || r.statusText);
  return j;
}

createApp({
  data() {
    return {
      tabs: ['Jobs', 'Activity', 'Logs', 'Settings'], tab: 'Jobs',
      state: { jobs: [], active: [], recent: [] }, cfg: {}, cfgLoaded: false,
      form: null, fs: null, targets: [], logs: [], logLevel: '',
      msg: '', msgErr: false, dayNames: ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'],
    };
  },
  computed: {
    runsList() { return [...this.state.active, ...this.state.recent]; },
  },
  mounted() {
    this.refresh();
    setInterval(() => this.refresh(), 2000);
  },
  watch: { tab(t) { if (t === 'Logs') this.loadLogs(); } },
  methods: {
    typeLabel(t) { return { STANDARD: 'Standard', DATE_ORDERED: 'Date Ordered', MIRROR: 'Mirror' }[t] || t; },
    toast(m, err) { this.msg = m; this.msgErr = !!err; setTimeout(() => { if (this.msg === m) this.msg = ''; }, 6000); },
    async guard(fn) { try { return await fn(); } catch (e) { this.toast(e.message, true); } },
    async refresh() {
      try {
        this.state = await api('GET', '/api/state');
        if (!this.cfgLoaded) { this.cfg = { serverHost: this.state.serverHost, serverPort: this.state.serverPort, user: this.state.user, password: '', deviceId: this.state.deviceId, parallelism: this.state.parallelism }; this.cfgLoaded = true; if (!this.state.user) this.tab = 'Settings'; }
        if (this.tab === 'Logs' && this.state.active.length) this.loadLogs();
      } catch (e) { /* service unreachable */ }
    },
    fmt(ms) { return ms ? new Date(ms).toLocaleString() : ''; },
    describe(s) {
      if (!s || s.mode === 'manual') return 'manual';
      if (s.mode === 'interval') return 'every ' + s.intervalMinutes + ' min';
      if (s.mode === 'daily') return 'daily at ' + s.time;
      return 'weekly (' + s.days.map(d => this.dayNames[d - 1]).join(',') + ') at ' + s.time;
    },
    runOf(j) { return this.state.active.find(r => r.jobId === j.id); },
    pct(r) { const p = r.progress; if (!p) return null; if (p.bytesTotal > 0) return Math.floor(100 * p.bytesDone / p.bytesTotal); return p.filesTotal > 0 ? Math.floor(100 * p.filesDone / p.filesTotal) : null; },
    phase(r) { const p = r.progress; return p ? p.phase + (p.filesTotal ? ' ' + p.filesDone + '/' + p.filesTotal : '') : ''; },
    jobName(id) { const j = (this.state.jobs || []).find(x => x.id === id); return j ? j.name : id; },
    newJob() { this.form = { name: '', sourcePath: '', target: '', type: 'STANDARD', forceDeletions: false, enabled: true, schedule: { mode: 'manual', intervalMinutes: 60, time: '02:00', days: [1, 2, 3, 4, 5, 6, 7] } }; if (!this.targets.length) this.loadTargets(true); },
    editJob(j) { this.form = JSON.parse(JSON.stringify(j)); if (!this.targets.length) this.loadTargets(true); },
    toggleDay(d) { const a = this.form.schedule.days; const i = a.indexOf(d); if (i >= 0) a.splice(i, 1); else a.push(d); },
    async saveJob() {
      await this.guard(async () => {
        if (this.form.id) await api('PUT', '/api/jobs/' + this.form.id, this.form); else await api('POST', '/api/jobs', this.form);
        this.form = null; this.fs = null; this.toast('Job saved'); this.refresh();
      });
    },
    async delJob(j) { if (confirm('Delete job "' + j.name + '"? (Backed-up data on the server is kept.)')) await this.guard(async () => { await api('DELETE', '/api/jobs/' + j.id); this.refresh(); }); },
    async run(j, force) {
      if (force && !confirm('Force run overrides the mirror deletion guard. Continue?')) return;
      await this.guard(async () => { await api('POST', '/api/jobs/' + j.id + '/run', { force }); this.refresh(); });
    },
    async restore(j) {
      const extra = j.type === 'MIRROR' ? '\n\nThis is a MIRROR target: local files in this folder that are not on the server will be moved to the local trash (kept 30 days).' : '';
      if (!confirm('Restore "' + j.name + '" from the server into\n' + j.sourcePath + '\n\nExisting local files with the same name will be overwritten.' + extra)) return;
      await this.guard(async () => { await api('POST', '/api/jobs/' + j.id + '/restore', { confirmed: true }); this.refresh(); });
    },
    async cancel(r) { await this.guard(async () => { await api('POST', '/api/runs/' + r.id + '/cancel', {}); this.refresh(); }); },
    async answer(r, yes) { await this.guard(async () => { await api('POST', '/api/runs/' + r.id + '/answer', { yes }); this.refresh(); }); },
    async browse(p) { await this.guard(async () => { this.fs = await api('GET', '/api/fs?path=' + encodeURIComponent(p || '')); }); },
    async loadTargets(quiet) {
      try { this.targets = (await api('GET', '/api/targets')).targets; if (!quiet) this.toast(this.targets.length + ' target(s) available'); }
      catch (e) { if (!quiet) this.toast(e.message, true); }
    },
    async loadLogs() { await this.guard(async () => { this.logs = (await api('GET', '/api/logs?limit=500&level=' + this.logLevel)).logs; }); },
    async saveCfg() { await this.guard(async () => { await api('PUT', '/api/config', this.cfg); this.cfg.password = ''; this.toast('Saved'); this.refresh(); }); },
    async testConn() { await this.guard(async () => { await api('PUT', '/api/config', this.cfg); this.cfg.password = ''; const t = (await api('GET', '/api/targets')).targets; this.targets = t; this.toast('Connected; ' + t.length + ' target(s): ' + t.map(x => x.name).join(', ')); }); },
  },
}).mount('#app');
