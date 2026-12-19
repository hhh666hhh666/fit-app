import type { DatePickerProps } from 'element-plus'

// DatePicker 的 aria-label 只下发到输入框。弹出的日历是独立的 dialog。
export const calendarPopup: DatePickerProps['popperOptions'] = {
  modifiers: [{
    name: 'calendarLabel', enabled: true, phase: 'beforeWrite',
    fn({ state }) { state.attributes.popper['aria-label'] = '选择日期' }
  }]
}
