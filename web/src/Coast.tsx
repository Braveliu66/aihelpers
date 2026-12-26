// A compact illustration of a seaside campus for the desktop header.
export function Coast() {
  const row = (n: number, fn: (i: number) => React.ReactNode) => Array.from({ length: n }, (_, i) => fn(i))
  return (
    <svg
      className="coast"
      preserveAspectRatio="xMaxYMax meet"
      viewBox="0 0 700 144"
      aria-hidden="true"
      xmlns="http://www.w3.org/2000/svg"
    >
      <defs>
        <linearGradient id="sea" x2="0" y2="1">
          <stop stopColor="#8acccc" />
          <stop offset="1" stopColor="#b9e5dc" />
        </linearGradient>
        <linearGradient id="fade">
          <stop stopColor="white" stopOpacity="0" />
          <stop offset=".31" stopColor="white" />
        </linearGradient>
        <mask id="horizon">
          <rect width="700" height="144" fill="url(#fade)" />
        </mask>
        <g id="tree">
          <path d="M0 1V-12" stroke="#346b5c" strokeWidth="2" />
          <path d="M-7-7Q0-45 7-7Q7-3 0-2T-7-7" fill="currentColor" />
          <path d="M0-3L0-21 6-7Q6-4 0-3" fill="#12685f" opacity=".28" />
        </g>
        <g id="hall">
          <path d="M0 0H102V48H0Z" fill="#fff6dd" />
          <path d="M-4 0L6-9H92L106 0Z" fill="#df9071" />
          <path d="M-3 0H105M-2 3H104M-1 29H103" stroke="#f5be95" strokeWidth="2" />
          {row(9, (i) => (
            <path
              key={i}
              transform={'translate(' + (i * 11 + 3) + ' 0)'}
              d="M0 25V12Q3.5 5 7 12V25ZM0 46V34H7V46Z"
              fill="#7cadad"
              stroke="#e8d8b8"
              strokeWidth="1.2"
            />
          ))}
        </g>
      </defs>
      <g mask="url(#horizon)">
        <circle cx="364" cy="48" r="29" fill="#ffdf98" />
        <path
          fill="#fff"
          opacity=".8"
          d="M181 53h138q-4-9-24-9-19-23-49-7-22-8-36 10-15-2-29 6M437 34h80q-4-5-15-5-15-13-29-2-12-4-19 3Z M580 57h132q-10-10-31-10-23-29-51-5-10-2-16 6Z"
        />
        <path
          fill="#b2dad4"
          d="M0 101Q127 57 200 76T327 78Q365 64 414 77Q482 53 570 69Q630 40 700 77V118H0Z"
        />
        <path fill="#8fc6c0" d="M0 79Q132 35 271 89L394 91Q452 60 489 84Q599 85 700 45V108H0Z" />
        <path fill="url(#sea)" d="M0 92H700V144H0Z" />
        <path
          d="M208 99h78m103-1h41m-171 18h52m-143 16h109m57-9h58m-182-9h31m118-10h14m16 8h27m-75 24h46m-160-30h28"
          stroke="#f2ffff"
          strokeWidth="1.6"
          strokeLinecap="round"
        />
        <path fill="white" d="M311 106l14-28v28Zm17 0V86l9 20Z" />
        <path fill="#588e8b" d="M309 108h30l-6 4h-18Z" />
        <path
          d="M405 33q6-1 10 5 3-8 10-9m-40-8q5 0 8 3 2-6 8-7m33 30q3-1 6 2 2-5 6-6"
          stroke="#527f7b"
          strokeWidth="1.8"
          fill="none"
          strokeLinecap="round"
        />
        <path fill="#70ad92" d="M398 116q-3-16 17-17 2-18 20-11l26-17 141 19Q688 45 709 68v80H377Z" />
        <use href="#hall" x="445" y="74" />
        <use href="#hall" x="574" y="74" />
        <g transform="translate(561 0)">
          <rect x="-32" y="64" width="64" height="61" fill="#f8e7c1" />
          <rect x="-22" y="39" width="44" height="86" fill="#fff9e9" />
          <path fill="#e48d6d" d="M-29 41L0 20 29 41Zm-10 27 13-10h52l13 10Z" />
          <path fill="#fff9e9" d="M-36 73L0 55 36 73Z" />
          <path d="M-36 73h72M-23 42h46" stroke="#e7b585" strokeWidth="3" />
          <circle cx="0" cy="51" r="6.4" fill="white" stroke="#609492" strokeWidth="2" />
          <path d="M0 46v5l4 2M0 22V8" stroke="#61938b" fill="none" />
          <path d="M0 8l14 4-14 4Z" fill="#da7757" />
          {row(5, (i) => (
            <rect key={i} x={i * 12 - 28} y="77" width="8" height="43" fill="#65969a" />
          ))}
          <path d="M-34 98h68" stroke="#f5d6a6" strokeWidth="3" />
        </g>
        {row(32, (i) => (
          <use
            href="#tree"
            key={i}
            transform={
              'translate(' +
              (392 + i * 10) +
              ' ' +
              (128 - (i % 4) * 3) +
              ') scale(' +
              (i > 12 && i < 20 ? 0.55 : 1 + ((i * 7) % 6) / 7) +
              ')'
            }
            color={['#438f78', '#71af78', '#9fc978', '#639f78'][i % 4]}
          />
        ))}
        <path d="M309 144q57-12 98-12 65-15 138-9 77-8 155-5v26Z" fill="#7fbd88" />
        <path fill="#377f70" d="M353 146q61-20 126-12l57 12Zm202 0q65-12 145-22v22Z" />
        <path fill="#f9e6b9" d="M551 123h20l-32 23h-70Z" />
      </g>
    </svg>
  )
}
