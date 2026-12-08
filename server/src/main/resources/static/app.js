const { createApp } = Vue;

async function api(method, url, body) {
  const res = await fetch(url, {
    method, credentials: 'same-origin',
    headers: body !== undefined ? { 'Content-Type': 'application/json' } : {},
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  let data = null;
  try { data = await res.json(); } catch (e) { /* empty */ }
  if (!res.ok) {
    const err = new Error((data && data.error) || res.statusText);
    err.status = res.status;
    throw err;
  }
  return data;
}

const fmtDate = ms => ms ? new Date(Number(ms)).toLocaleString() : '-';
const fmtSize = n => {
  n = Number(n); if (isNaN(n)) return '-';
  const u = ['B', 'KB', 'MB', 'GB', 'TB']; let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return (i ? n.toFixed(1) : n) + ' ' + u[i];
};

const SessionsTable = {
  props: ['rows', 'kill'],
  emits: ['kill'],
  methods: { date: fmtDate, size: fmtSize },
  template: `<table>
    <tr><th>User</th><th>Device</th><th>Target</th><th>Mode</th><th>Started</th><th>Progress</th><th>Bytes</th><th v-if="kill"></th></tr>
    <tr v-for="s in rows" :key="s.id"><td>{{ s.user }}</td><td>{{ s.device }}</td><td>{{ s.target }} <span v-if="s.dryRun" class="badge-dry">DRY RUN</span></td><td>{{ s.mode }} / {{ s.type }}</td>
      <td>{{ date(s.startMs) }}</td>
      <td>{{ s.uploaded + s.overwritten + s.conflicts }} / {{ s.planned }} <small>(failed {{ s.failed }}, deleted {{ s.deleted }})</small></td>
      <td>{{ size(s.bytes) }}</td>
      <td v-if="kill"><button class="danger" @click="$emit('kill', s)">Kill</button></td></tr>
    <tr v-if="!rows.length"><td colspan="8">No active sessions.</td></tr></table>`,
};

const RunsTable = {
  props: ['rows', 'all'],
  emits: ['plan'],
  methods: { date: fmtDate, size: fmtSize, isDry: r => r.dry_run === true || r.dry_run === 1 || r.dry_run === '1' },
  template: `<table>
    <tr><th>Start</th><th>End</th><th v-if="all">User</th><th>Device</th><th>Target</th><th>Mode</th><th>Outcome</th><th>New</th><th>Overw.</th><th>Confl.</th><th>Skipped</th><th>Deleted</th><th>Failed</th><th>Bytes</th><th>Message</th><th></th></tr>
    <tr v-for="r in rows" :key="r.id"><td>{{ date(r.start_ms) }}</td><td>{{ date(r.end_ms) }}</td><td v-if="all">{{ r.username }}</td><td>{{ r.device }}</td>
      <td>{{ r.target_name }}</td><td>{{ r.run_mode }}/{{ r.backup_type }} <span v-if="isDry(r)" class="badge-dry">DRY RUN</span></td><td :class="'o-'+r.outcome">{{ r.outcome }}</td>
      <td>{{ r.uploaded }}</td><td>{{ r.overwritten }}</td><td>{{ r.conflicts }}</td><td>{{ r.skipped }}</td><td>{{ r.deleted }}</td><td>{{ r.failed }}</td>
      <td>{{ size(r.bytes) }}</td><td>{{ r.msg }}</td>
      <td><button v-if="isDry(r)" @click="$emit('plan', r)">Planned actions</button></td></tr>
    <tr v-if="!rows.length"><td colspan="16">No runs yet.</td></tr></table>`,
};

createApp({
  components: { SessionsTable, RunsTable },
  data() {
    return {
      me: null, tab: 'my', error: '', info: '', timer: null,
      loginForm: { username: '', password: '' }, pw: { old: '', new: '' },
      myTargets: [], myRuns: [], mySessions: [],
      users: [], targets: [], conflicts: [], sessions: [], settings: null, excludeText: '', timeoutMin: 15,
      planView: null, dryWas: true, selfbackup: null, allRuns: [], logs: [], logFilter: { level: '', q: '', user: '' },
      newUser: { username: '', password: '', role: 'user' },
      newTarget: { userId: null, name: '', folder: '', description: '', typeHint: '' },
    };
  },
  computed: {
    tabs() {
      const t = [{ id: 'my', label: 'My backups' }];
      if (this.me && this.me.role === 'admin') t.push(
        { id: 'users', label: 'Users' }, { id: 'targets', label: 'Targets' }, { id: 'conflicts', label: 'Conflicts' },
        { id: 'sessions', label: 'Sessions' }, { id: 'settings', label: 'Settings' }, { id: 'selfbackup', label: 'Self-backup' },
        { id: 'runs', label: 'All runs' }, { id: 'logs', label: 'Logs' });
      return t;
    },
  },
  methods: {
    date: fmtDate, size: fmtSize,
    async call(fn) {
      try { this.error = ''; return await fn(); }
      catch (e) {
        if (e.status === 401) { this.me = null; }
        else if (e.message === 'PASSWORD_CHANGE_REQUIRED') { await this.loadMe(); }
        else this.error = e.message;
      }
    },
    async loadMe() { try { this.me = await api('GET', '/api/me'); } catch (e) { this.me = null; } },
    async login() {
      await this.call(async () => {
        this.me = await api('POST', '/api/login', this.loginForm);
        this.loginForm.password = '';
        this.startTimer();
        this.go('my');
      });
    },
    async logout() { await api('POST', '/api/logout', {}); this.me = null; clearInterval(this.timer); this.timer = null; },
    startTimer() {
      if (this.timer) return;
      this.timer = setInterval(() => { if (this.me && ['my', 'sessions', 'targets', 'conflicts'].includes(this.tab)) this.refresh(); }, 5000);
    },
    async changePassword() {
      await this.call(async () => {
        await api('POST', '/api/me/password', { oldPassword: this.pw.old, newPassword: this.pw.new });
        this.pw = { old: '', new: '' };
        this.info = 'Password changed.';
        await this.loadMe();
        this.go('my');
      });
    },
    go(t) { this.tab = t; this.refresh(); },
    async refresh() {
      if (!this.me || this.me.mustChangePassword) return;
      await this.call(async () => {
        switch (this.tab) {
          case 'my':
            [this.myTargets, this.myRuns, this.mySessions] = await Promise.all([api('GET', '/api/my/targets'), api('GET', '/api/my/runs'), api('GET', '/api/my/sessions')]);
            break;
          case 'users': this.users = await api('GET', '/api/admin/users'); break;
          case 'targets':
            [this.targets, this.users] = await Promise.all([api('GET', '/api/admin/targets'), api('GET', '/api/admin/users')]);
            if (!this.newTarget.userId && this.users.length) this.newTarget.userId = this.users[0].id;
            break;
          case 'conflicts': this.conflicts = await api('GET', '/api/admin/conflicts'); break;
          case 'sessions': this.sessions = await api('GET', '/api/admin/sessions'); break;
          case 'settings':
            if (!this.settings || !this._editing) {
              this.settings = await api('GET', '/api/admin/settings');
              this.excludeText = this.settings.excludePatterns.join('\n');
              this.timeoutMin = Math.round(this.settings.inactivityTimeoutSec / 60);
              this.dryWas = this.settings.dryRunDefault;
            }
            break;
          case 'selfbackup': this.selfbackup = await api('GET', '/api/admin/selfbackup'); break;
          case 'runs': this.allRuns = await api('GET', '/api/admin/runs'); break;
          case 'logs': await this.loadLogs(); break;
        }
      });
    },
    async addUser() { await this.call(async () => { await api('POST', '/api/admin/users', this.newUser); this.newUser = { username: '', password: '', role: 'user' }; this.info = 'User created; they must change the password at first login.'; await this.refresh(); }); },
    async setRole(u, role) { await this.call(async () => { await api('PUT', `/api/admin/users/${u.id}/role`, { role }); await this.refresh(); }); },
    async resetPw(u) { const p = prompt('New temporary password for ' + u.username); if (p) await this.call(async () => { await api('PUT', `/api/admin/users/${u.id}/password`, { password: p }); this.info = 'Password reset.'; await this.refresh(); }); },
    async delUser(u) { if (confirm('Delete user ' + u.username + '?')) await this.call(async () => { await api('DELETE', `/api/admin/users/${u.id}`); await this.refresh(); }); },
    async addTarget() {
      await this.call(async () => {
        const r = await api('POST', '/api/admin/targets', this.newTarget);
        this.info = r.warning ? 'Target created. WARNING: ' + r.warning : 'Target created; index scan started.';
        this.newTarget.name = ''; this.newTarget.folder = ''; this.newTarget.description = '';
        await this.refresh();
      });
    },
    async openPlan(r) { await this.call(async () => { this.planView = await api('GET', `/api/${this.me.role === 'admin' && this.tab === 'runs' ? 'admin' : 'my'}/runs/${r.id}/plan?limit=2000`); }); },
    async setDry(t, mode) {
      if (mode === 'LIVE' && !confirm('Switch target "' + t.name + '" LIVE?\n\nBackups to this target will really store, overwrite and (mirror) move files. Only do this after checking the planned actions of a dry run.')) return;
      await this.call(async () => { await api('PUT', `/api/admin/targets/${t.id}/dryrun`, { mode, confirmLive: mode === 'LIVE' }); this.info = 'Target "' + t.name + '" is now ' + mode + '.'; await this.refresh(); });
    },
    async unbind(t) {
      if (!confirm('Clear the device binding of mirror target "' + t.name + '" (' + t.boundDevice + ')? The next device that runs a live mirror backup becomes the owner.')) return;
      await this.call(async () => { await api('POST', `/api/admin/targets/${t.id}/unbind`, {}); this.info = 'Binding cleared.'; await this.refresh(); });
    },
    async scan(t) { await this.call(async () => { await api('POST', `/api/admin/targets/${t.id}/scan`, {}); this.info = 'Index scan started.'; await this.refresh(); }); },
    async delTarget(t) { if (confirm('Remove target ' + t.name + ' (files on disk are kept)?')) await this.call(async () => { await api('DELETE', `/api/admin/targets/${t.id}`); await this.refresh(); }); },
    async resolve(c, resolution) { await this.call(async () => { const r = await api('POST', `/api/admin/conflicts/${c.id}/resolve`, { resolution }); this.info = r.result; await this.refresh(); }); },
    async kill(s) { if (confirm('Kill session of ' + s.user + ' on ' + s.target + '?')) await this.call(async () => { await api('DELETE', `/api/admin/sessions/${s.id}`); await this.refresh(); }); },
    async saveSettings() {
      await this.call(async () => {
        const s = Object.assign({}, this.settings, {
          excludePatterns: this.excludeText.split('\n').map(x => x.trim()).filter(Boolean),
          inactivityTimeoutSec: Math.round(this.timeoutMin * 60),
        });
        const goingLive = this.settings.dryRunDefault === false && this.dryWas !== false;
        if (goingLive && !confirm('Turn dry run OFF by default? Every target without its own override will then really write data.')) return;
        this.settings = await api('PUT', '/api/admin/settings?confirmLive=' + goingLive, s);
        this.dryWas = this.settings.dryRunDefault;
        this.info = 'Settings saved.';
      });
    },
    async runSelfBackup() { await this.call(async () => { this.selfbackup = await api('POST', '/api/admin/selfbackup/run', {}); }); },
    async loadLogs() {
      const p = new URLSearchParams();
      for (const k of ['level', 'q', 'user']) if (this.logFilter[k]) p.set(k, this.logFilter[k]);
      this.logs = await api('GET', '/api/admin/logs?' + p.toString());
    },
  },
  async mounted() {
    await this.loadMe();
    if (this.me && !this.me.mustChangePassword) this.refresh();
    this.startTimer();
  },
}).mount('#app');
