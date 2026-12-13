import { setMotionPreference, useMotionPreference } from '../motion/interfaceMotion'

export function InterfaceMotionSwitch() {
  const preference = useMotionPreference()
  return <button type="button" className="interface-motion-switch" role="switch" aria-checked={preference === 'on'}
    aria-disabled={preference === 'system' || undefined}
    aria-description={preference === 'system' ? 'Animations are off while your system accessibility settings require it.' : undefined}
    onClick={() => setMotionPreference(preference !== 'on')}>
    Interface animations <span aria-hidden="true">{preference === 'on' ? 'On' : preference === 'off' ? 'Off' : 'Off (system)'}</span>
  </button>
}
