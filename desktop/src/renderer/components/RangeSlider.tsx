import React from 'react'

interface RangeSliderProps {
  id?: string
  min: number
  max: number
  step?: number
  value: number
  disabled?: boolean
  thick?: boolean
  ariaLabel?: string
  ariaValueText?: string
  onChange: (value: number) => void
}

export function RangeSlider({
  id,
  min,
  max,
  step = 1,
  value,
  disabled = false,
  thick = false,
  ariaLabel,
  ariaValueText,
  onChange,
}: RangeSliderProps): React.ReactElement {
  const cssVars = {
    '--attr-min': min,
    '--attr-max': max,
    '--control-value': value,
  } as React.CSSProperties

  return (
    <input
      id={id}
      type="range"
      className={`sc-range${thick ? ' thick' : ''}`}
      min={min}
      max={max}
      step={step}
      value={value}
      disabled={disabled}
      aria-label={ariaLabel}
      aria-valuetext={ariaValueText}
      style={cssVars}
      onChange={(e) => onChange(Number(e.target.value))}
    />
  )
}
