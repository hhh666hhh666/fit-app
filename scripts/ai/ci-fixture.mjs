// 构造 gh run view 的最小步骤记录，不访问远端。
import { builds, exempt, jobs, mandatory, scope } from './watch-ci.mjs';

export function ciJobs(omitted = []) {
  const step = (name, ran = true) => ({ name, status: 'completed', conclusion: ran ? 'success' : 'skipped' });
  return jobs.map(name => {
    const steps = (mandatory[name] ?? []).map(task => step(task));
    if (name === scope) {
      steps.push(step('核定本次构建范围'));
      for (const key of ['frontend', 'admin', 'backend', 'android', 'android_tools', 'android_repair']) {
        steps.push(step('免构建 ' + key, omitted.includes(key)));
      }
    }
    if (builds[name]) {
      const [key, ...tasks] = builds[name];
      const skip = omitted.includes(key);
      steps.push(step(exempt, skip), ...tasks.map(t => step(t, !skip)));
    }
    return { ...step(name), steps };
  });
}
