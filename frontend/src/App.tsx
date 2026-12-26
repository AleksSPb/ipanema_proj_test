import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { Calendar, dateFnsLocalizer, type Event, type View } from 'react-big-calendar'
import { format, parse, startOfWeek, getDay } from 'date-fns'
import { ru } from 'date-fns/locale'
import 'react-big-calendar/lib/css/react-big-calendar.css'

const localizer = dateFnsLocalizer({ format, parse, startOfWeek: (date: Date) => startOfWeek(date, { weekStartsOn: 1 }), getDay, locales: { ru } })
const API = '/api/v1'
type Business = { id: string; name: string; slug: string; timezone: string }
type Me = { id: string; phone: string; name: string | null; businesses: Business[] }
type Room = { id: string; name: string; slotMinutes: number; minDurationMinutes: number; active: boolean }
type Booking = { id: string; roomId: string; roomName: string; startsAt: string; endsAt: string; status: string; totalPrice: number; version: number; client: { name: string; phone: string }; businessName?: string }
type FreeSlot = { startsAt: string; endsAt: string }
const BOOKING_STATUS: Record<string, string> = { CONFIRMED: 'Подтверждена', CANCELLED: 'Отменена', COMPLETED: 'Завершена' }
const DURATION_OPTIONS = [[1, '1 час'], [2, '2 часа'], [3, '3 часа'], [4, '4 часа'], [6, '6 часов'], [8, '8 часов'], [12, '12 часов'], [24, '1 сутки'], [48, '2 суток'], [72, '3 суток']] as const

function zonedParts(timezone: string, instant: Date): { date: string; time: string } {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: timezone, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).formatToParts(instant)
  const value = (type: string) => parts.find((part) => part.type === type)?.value ?? ''
  return { date: `${value('year')}-${value('month')}-${value('day')}`, time: `${value('hour')}:${value('minute')}` }
}

function bookingWindow(timezone: string, startsAt: string, endsAt: string): string {
  const start = zonedParts(timezone, new Date(startsAt))
  const end = zonedParts(timezone, new Date(endsAt))
  return `${start.date} ${start.time} — ${end.date === start.date ? end.time : `${end.date} ${end.time}`}`
}

function zonedOffsetDateTime(timezone: string, date: string, time: string): string {
  const [year, month, day] = date.split('-').map(Number)
  const [hour, minute] = time.split(':').map(Number)
  const desired = Date.UTC(year, month - 1, day, hour, minute)
  let instant = desired
  for (let attempt = 0; attempt < 2; attempt++) {
    const current = zonedParts(timezone, new Date(instant))
    const [cy, cm, cd] = current.date.split('-').map(Number)
    const [ch, cmin] = current.time.split(':').map(Number)
    instant += desired - Date.UTC(cy, cm - 1, cd, ch, cmin)
  }
  const offsetMinutes = Math.round((desired - instant) / 60000)
  const sign = offsetMinutes < 0 ? '-' : '+'
  const abs = Math.abs(offsetMinutes)
  const offset = `${sign}${String(Math.floor(abs / 60)).padStart(2, '0')}:${String(abs % 60).padStart(2, '0')}`
  return `${date}T${time}:00${offset}`
}

function calendarEventsFor(bookings: Booking[]): Array<Event & { resource?: Booking }> {
  return bookings.flatMap((booking) => {
    const events: Array<Event & { resource?: Booking }> = []
    const end = new Date(booking.endsAt)
    let cursor = new Date(booking.startsAt)
    while (cursor < end) {
      const nextHour = new Date(cursor)
      nextHour.setHours(nextHour.getHours() + 1, 0, 0, 0)
      const segmentEnd = nextHour < end ? nextHour : end
      const endsAtMidnight = segmentEnd.getHours() === 0 && segmentEnd.getMinutes() === 0
        && segmentEnd.getSeconds() === 0 && segmentEnd.getMilliseconds() === 0
      const displayEnd = endsAtMidnight ? new Date(segmentEnd.getTime() - 1) : segmentEnd
      events.push({
        title: booking.roomName,
        start: new Date(cursor),
        end: new Date(displayEnd),
        allDay: false,
        resource: booking,
      })
      cursor = segmentEnd
    }
    return events
  })
}

const ROOM_COLORS = ['#2e75a8', '#7861a8', '#258574', '#b05e38', '#527b42', '#ab4a72', '#56719a', '#987237']
function roomColor(roomId: string): string {
  let hash = 0
  for (const character of roomId) hash = (hash * 31 + character.charCodeAt(0)) | 0
  return ROOM_COLORS[Math.abs(hash) % ROOM_COLORS.length]
}

async function request<T>(path: string, method = 'GET', body?: unknown, token = localStorage.getItem('booking-token'), extraHeaders: Record<string, string> = {}): Promise<T> {
  const response = await fetch(`${API}${path}`, {
    method,
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}), ...extraHeaders },
    ...(body ? { body: JSON.stringify(body) } : {}),
  })
  if (!response.ok) {
    const text = await response.text()
    let detail = ''
    try {
      const payload = JSON.parse(text) as { detail?: string; message?: string }
      detail = payload.detail || payload.message || ''
    } catch { /* Ответ не в формате JSON. Покажем сообщение по endpoint ниже. */ }
    throw new Error(detail || endpointErrorMessage(path, method, response.status))
  }
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

function endpointErrorMessage(path: string, method: string, status: number): string {
  if (status === 401) return path.includes('/public/') && path.endsWith('/bookings')
    ? 'Войдите в аккаунт, чтобы подтвердить бронь.'
    : 'Сессия завершилась. Войдите в аккаунт и повторите действие.'
  if (status === 409 && path.includes('/public/') && path.endsWith('/bookings'))
    return 'Этот интервал только что заняли. Обновите свободное время и выберите другой слот.'
  if (status === 409 && path.endsWith('/cancel')) return 'Бронь уже отменена или завершена.'
  if (status === 404 && path.endsWith('/cancel')) return 'Бронь не найдена.'
  if (status === 409 && method === 'PATCH') return 'Бронь была изменена другим запросом или выбранное время уже занято. Обновите список и попробуйте снова.'
  if (status === 422 && (path.endsWith('/quote') || path.endsWith('/bookings')))
    return 'Выбранная длительность не помещается в расписание или для части времени нет тарифа. Выберите другой слот или длительность.'
  if (path.includes('/availability')) return 'Не удалось загрузить свободное время. Попробуйте выбрать другую дату или обновите страницу.'
  if (path.endsWith('/quote')) return 'Не удалось рассчитать стоимость для выбранного интервала.'
  if (path.includes('/public/') && path.endsWith('/rooms')) return 'Не удалось загрузить информацию о зале. Проверьте публичную ссылку.'
  if (path.includes('/public/') && path.endsWith('/bookings') && method === 'POST')
    return 'Не удалось создать бронь. Проверьте выбранное время и попробуйте ещё раз.'
  return `Не удалось выполнить запрос (${status}). Попробуйте ещё раз.`
}

export default function App() {
  const location = useLocation()
  const [me, setMe] = useState<Me | null>(null)
  const [authChecked, setAuthChecked] = useState(false)
  const [error, setError] = useState('')
  const refreshMe = useCallback(async () => {
    const token = localStorage.getItem('booking-token')
    if (!token) { setAuthChecked(true); return }
    try { setMe(await request<Me>('/me')) } catch { localStorage.removeItem('booking-token'); setMe(null) }
    setAuthChecked(true)
  }, [])
  useEffect(() => { void refreshMe() }, [refreshMe])

  if (location.pathname.startsWith('/b/')) return <PublicPage me={me} onError={setError} error={error} />
  if (!authChecked) return <main className="narrow">Загружаю…</main>
  if (!me) return <Login onDone={refreshMe} onError={setError} error={error} />
  if (location.pathname === '/my-bookings') return <MyBookings me={me} onError={setError} error={error} />
  return <AdminHome me={me} onError={setError} error={error} />
}

function Login({ onDone, onError, error }: { onDone: () => Promise<void>; onError: (message: string) => void; error: string }) {
  const [phone, setPhone] = useState('+7')
  const [code, setCode] = useState('0000')
  const [requested, setRequested] = useState(false)
  const submit = async (e: React.FormEvent) => {
    e.preventDefault(); onError('')
    try {
      if (!requested) { await request('/auth/code', 'POST', { phone }, null); setRequested(true); return }
      const result = await request<{ token: string }>('/auth/verify', 'POST', { phone, code }, null)
      localStorage.setItem('booking-token', result.token)
      await onDone()
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось войти') }
  }
  return <main className="narrow card">
    <h1>Запись в залы</h1><p className="muted">Войдите по телефону, чтобы управлять бизнесом или своими бронями.</p>
    <form onSubmit={submit} className="stack">
      <label>Телефон<input value={phone} onChange={(e) => setPhone(e.target.value)} placeholder="+79990000000" required /></label>
      {requested && <label>Код из SMS<input value={code} onChange={(e) => setCode(e.target.value)} required /></label>}
      {error && <p className="error">{error}</p>}
      <button>{requested ? 'Войти' : 'Получить код'}</button>
      {requested && <small className="muted">В демонстрационном режиме код: 0000</small>}
    </form>
  </main>
}

function AdminHome({ me, onError, error }: { me: Me; onError: (message: string) => void; error: string }) {
  const [business, setBusiness] = useState<Business | null>(me.businesses[0] ?? null)
  const [name, setName] = useState('')
  const [slug, setSlug] = useState('')
  const [timezone, setTimezone] = useState('Europe/Moscow')
  const [rooms, setRooms] = useState<Room[]>([])
  const [roomName, setRoomName] = useState('')
  const [bookings, setBookings] = useState<Booking[]>([])
  const [selectedBookingId, setSelectedBookingId] = useState('')
  const [moving, setMoving] = useState<Booking | null>(null)
  const [moveRoomId, setMoveRoomId] = useState('')
  const [moveDate, setMoveDate] = useState('')
  const [moveStart, setMoveStart] = useState('')
  const [moveDuration, setMoveDuration] = useState(1)
  const [savingMove, setSavingMove] = useState(false)
  const [calendarDate, setCalendarDate] = useState(() => new Date())
  const [calendarView, setCalendarView] = useState<View>('week')
  const [busy, setBusy] = useState(false)
  const load = useCallback(async () => {
    if (!business) return
    try {
      const [roomList, bookingList] = await Promise.all([
        request<Room[]>(`/businesses/${business.id}/rooms`),
        request<Booking[]>(`/businesses/${business.id}/bookings?from=${encodeURIComponent(new Date().toISOString())}&to=${encodeURIComponent(new Date(Date.now() + 30 * 86400000).toISOString())}`),
      ])
      setRooms(roomList)
      setBookings(bookingList)
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось загрузить данные') }
  }, [business, onError])
  useEffect(() => { void load() }, [load])
  const cancelBooking = async (id: string) => {
    if (!business) return
    try {
      await request(`/businesses/${business.id}/bookings/${id}/cancel`, 'POST')
      onError('')
      setMoving(null)
      await load()
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось отменить бронь.') }
  }
  const startMove = (booking: Booking) => {
    if (!business) return
    const start = zonedParts(business.timezone, new Date(booking.startsAt))
    const end = zonedParts(business.timezone, new Date(booking.endsAt))
    const minutes = (end.date === start.date ? 0 : 1440)
      + (Date.parse(`1970-01-01T${end.time}:00Z`) - Date.parse(`1970-01-01T${start.time}:00Z`)) / 60000
    setMoveRoomId(booking.roomId)
    setMoveDate(start.date)
    setMoveStart(start.time)
    setMoveDuration(Math.max(1, Math.round(minutes / 60)))
    setSelectedBookingId(booking.id)
    setMoving(booking)
    onError('')
  }
  const saveMove = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!business || !moving || !moveDate || !moveStart) return
    setSavingMove(true)
    try {
      const startsAt = zonedOffsetDateTime(business.timezone, moveDate, moveStart)
      const end = zonedParts(business.timezone, new Date(new Date(startsAt).getTime() + moveDuration * 3600000))
      const endsAt = zonedOffsetDateTime(business.timezone, end.date, end.time)
      await request(`/businesses/${business.id}/bookings/${moving.id}`, 'PATCH', {
        roomId: moveRoomId, startsAt, endsAt, version: moving.version,
      })
      onError('')
      setMoving(null)
      await load()
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось перенести бронь.') }
    finally { setSavingMove(false) }
  }

  const createBusiness = async (e: React.FormEvent) => {
    e.preventDefault(); setBusy(true)
    try { const created = await request<Business>('/businesses', 'POST', { name, slug, timezone }); setBusiness(created); onError('') }
    catch (err) { onError(err instanceof Error ? err.message : 'Не удалось создать бизнес') }
    finally { setBusy(false) }
  }
  const createRoom = async (e: React.FormEvent) => {
    e.preventDefault(); if (!business) return
    try { await request(`/businesses/${business.id}/rooms`, 'POST', { name: roomName, slotMinutes: 60, minDurationMinutes: 60 }); setRoomName(''); await load() }
    catch (err) { onError(err instanceof Error ? err.message : 'Не удалось создать зал') }
  }
  return <main className="page">
    <header className="topbar"><div><strong>Залы</strong><span className="muted"> · {me.phone}</span></div><nav><Link to="/my-bookings">Мои брони</Link><button className="link-button" onClick={() => { localStorage.removeItem('booking-token'); location.reload() }}>Выйти</button></nav></header>
    {business ? <>
      <section className="row heading"><div><h1>{business.name}</h1><p className="muted">Публичная ссылка: <Link to={`/b/${business.slug}`}>/b/{business.slug}</Link></p></div>
        {me.businesses.length > 1 && <select value={business.id} onChange={(e) => setBusiness(me.businesses.find((b) => b.id === e.target.value) ?? null)}>{me.businesses.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</select>}
      </section>
      <ErrorBanner message={error} />
      <div className="columns">
        <section className="card"><h2>Залы и правила</h2>
          {rooms.map((room) => <div className="room-card" key={room.id}><div><strong>{room.name}</strong><small>Бронь на 60 минут</small></div>{business && <RoomRulesEditor businessId={business.id} room={room} onError={onError} />}</div>)}
          <form onSubmit={createRoom} className="stack room-form"><h3>Добавить зал</h3>
            <label>Название<input value={roomName} onChange={(e) => setRoomName(e.target.value)} required /></label>
            <button>Создать зал</button>
          </form>
        </section>
        <section className="card calendar-card"><h2>Бронирования</h2><Calendar localizer={localizer} culture="ru" events={calendarEventsFor(bookings)} startAccessor="start" endAccessor="end" tooltipAccessor={() => ''} eventPropGetter={(event) => ({ style: { backgroundColor: roomColor(event.resource?.roomId ?? ''), borderColor: roomColor(event.resource?.roomId ?? ''), color: '#fff' } })} style={{ height: 620 }} views={['month', 'week', 'day', 'agenda']} date={calendarDate} view={calendarView} onNavigate={setCalendarDate} onView={setCalendarView} onSelectEvent={(event) => setSelectedBookingId(event.resource?.id ?? '')} showMultiDayTimes components={{ event: ({ title }) => <span className="calendar-event-title" title={title}>{title}</span> }} formats={{ timeGutterFormat: (date) => format(date, 'HH:mm'), agendaTimeFormat: (date) => format(date, 'HH:mm'), eventTimeRangeFormat: () => '', eventTimeRangeStartFormat: () => '', eventTimeRangeEndFormat: () => '', agendaTimeRangeFormat: ({ start, end }) => `${format(start, 'HH:mm')} – ${format(end, 'HH:mm')}` }} messages={{ today: 'Сегодня', previous: 'Назад', next: 'Вперёд', month: 'Месяц', week: 'Неделя', day: 'День', agenda: 'Список', date: 'Дата', time: 'Время', event: 'Бронь', noEventsInRange: 'Нет броней' }} />
          <h3>Ближайшие 30 дней</h3>
          {bookings.map((booking) => <div key={booking.id}>
            <article className={`booking-row${selectedBookingId === booking.id ? ' selected-booking' : ''}`}>
              <div><strong>{booking.roomName} · {booking.client.name || booking.client.phone}</strong>
                <p>{bookingWindow(business.timezone, booking.startsAt, booking.endsAt)}</p>
                <small>{BOOKING_STATUS[booking.status] ?? booking.status} · {booking.totalPrice} ₽</small>
              </div>
              {booking.status === 'CONFIRMED' && <div className="row">
                <button className="secondary" onClick={() => startMove(booking)}>Перенести</button>
                <button className="secondary" onClick={() => void cancelBooking(booking.id)}>Отменить</button>
              </div>}
            </article>
            {moving?.id === booking.id && <form className="stack move-form" onSubmit={saveMove}>
              <div className="row"><label>Зал<select value={moveRoomId} onChange={(e) => setMoveRoomId(e.target.value)}>{rooms.map((room) => <option key={room.id} value={room.id}>{room.name}</option>)}</select></label></div>
              <div className="row">
                <label>Дата<input type="date" value={moveDate} onChange={(e) => setMoveDate(e.target.value)} required /></label>
                <label>Начало<input type="time" value={moveStart} onChange={(e) => setMoveStart(e.target.value)} required /></label>
                <label>Длительность, ч<input type="number" min="1" max="72" value={moveDuration} onChange={(e) => setMoveDuration(Number(e.target.value))} required /></label>
              </div>
              <div className="row"><button disabled={savingMove}>Сохранить перенос</button><button type="button" className="secondary" onClick={() => setMoving(null)}>Отмена</button></div>
            </form>}
          </div>)}
          {bookings.length === 0 && <p className="muted">Броней на ближайшие 30 дней нет.</p>}
        </section>
      </div>
    </> : <main className="narrow card"><h1>Создайте бизнес</h1><form onSubmit={createBusiness} className="stack"><label>Название<input value={name} onChange={(e) => setName(e.target.value)} required /></label><label>Ссылка<input value={slug} onChange={(e) => setSlug(e.target.value.toLowerCase().replace(/[^a-z0-9-]/g, '-'))} placeholder="studio-center" required /></label><label>Часовой пояс<input value={timezone} onChange={(e) => setTimezone(e.target.value)} required /></label><button disabled={busy}>Создать</button></form><ErrorBanner message={error} /></main>}
  </main>
}

function PublicPage({ me, onError, error }: { me: Me | null; onError: (message: string) => void; error: string }) {
  const { slug = '' } = useParams()
  const [businessName, setBusinessName] = useState('')
  const [rooms, setRooms] = useState<Room[]>([])
  const [roomId, setRoomId] = useState('')
  const [date, setDate] = useState(new Date().toISOString().slice(0, 10))
  const [free, setFree] = useState<FreeSlot[]>([])
  const [selected, setSelected] = useState<FreeSlot | null>(null)
  const [durationHours, setDurationHours] = useState(1)
  const [quote, setQuote] = useState<number | null>(null)
  const [name, setName] = useState(me?.name ?? '')
  const [done, setDone] = useState(false)
  const navigate = useNavigate()
  useEffect(() => { void request<{ business: { name: string }; rooms: Room[] }>(`/public/${slug}/rooms`, 'GET', undefined, null).then((data) => { setBusinessName(data.business.name); setRooms(data.rooms); setRoomId(data.rooms[0]?.id ?? '') }).catch((err) => onError(err instanceof Error ? err.message : 'Не удалось загрузить информацию о зале.')) }, [slug, onError])
  useEffect(() => {
    if (!roomId) return
    setFree([])
    setSelected(null)
    setQuote(null)
    void request<{ free: FreeSlot[] }>(`/public/${slug}/rooms/${roomId}/availability?date=${date}&durationMinutes=${durationHours * 60}`, 'GET', undefined, null)
      .then((data) => { setFree(data.free); onError('') })
      .catch((err) => { setFree([]); onError(err instanceof Error ? err.message : 'Не удалось загрузить свободное время.') })
  }, [slug, roomId, date, durationHours, onError])
  useEffect(() => {
    if (!selected || !roomId) { setQuote(null); return }
    void request<{ total: number }>(`/public/${slug}/quote`, 'POST', { roomId, startsAt: selected.startsAt, endsAt: selected.endsAt }, null)
      .then((result) => { setQuote(result.total); onError('') })
      .catch((err) => { setQuote(null); onError(err instanceof Error ? err.message : 'Выбранный интервал не подходит по расписанию или тарифу.') })
  }, [selected, roomId, slug, onError])
  const book = async (e: React.FormEvent) => {
    e.preventDefault(); if (!selected || !roomId) return
    if (!me) { navigate('/'); return }
    try {
      await request(`/public/${slug}/bookings`, 'POST', { roomId, startsAt: selected.startsAt, endsAt: selected.endsAt, name }, undefined, { 'Idempotency-Key': crypto.randomUUID() })
      setDone(true); setSelected(null)
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось записаться') }
  }
  return <main className="narrow public-page"><header className="topbar"><Link to="/">← Главная</Link>{me ? <Link to="/my-bookings">Мои брони</Link> : <Link to="/">Войти</Link>}</header><section className="card">
    <p className="eyebrow">Онлайн-запись</p><h1>{businessName || 'Загрузка…'}</h1>
    <label>Зал<select value={roomId} onChange={(e) => { setRoomId(e.target.value); setSelected(null) }}>{rooms.map((room) => <option key={room.id} value={room.id}>{room.name}</option>)}</select></label>
    <label>Дата<input type="date" value={date} min={new Date().toISOString().slice(0, 10)} onChange={(e) => { setDate(e.target.value); setSelected(null) }} /></label>
    <label>Длительность<select value={durationHours} onChange={(e) => { setDurationHours(Number(e.target.value)); setSelected(null); setQuote(null); onError('') }}>{DURATION_OPTIONS.map(([value, text]) => <option key={value} value={value}>{text}</option>)}</select></label>
    <h2>Свободное время на эту длительность</h2><div className="slot-grid">{free.map((slot) => <button key={slot.startsAt} className={selected?.startsAt === slot.startsAt ? 'selected' : 'secondary'} onClick={() => setSelected(slot)}>{new Date(slot.startsAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}</button>)}{free.length === 0 && <p className="muted">{error || 'Нет свободных интервалов на выбранную длительность.'}</p>}</div>
    {selected && <form className="stack booking-form" onSubmit={book}><p className="muted">{new Date(selected.startsAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}–{new Date(selected.endsAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}</p><p className="price-total">{quote === null ? 'Проверяю расписание и тариф…' : `Стоимость: ${quote} ₽`}</p><label>Имя<input value={name} onChange={(e) => setName(e.target.value)} required /></label><button disabled={quote === null}>Подтвердить бронь</button></form>}
    {done && <p className="success">Бронь создана. Она доступна в разделе «Мои брони».</p>}<ErrorBanner message={error} />
  </section></main>
}

function MyBookings({ me, onError, error }: { me: Me; onError: (message: string) => void; error: string }) {
  const [bookings, setBookings] = useState<Array<Booking & { businessName: string }>>([])
  const load = useCallback(async () => { try { setBookings(await request('/me/bookings')); onError('') } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось загрузить брони.') } }, [onError])
  useEffect(() => { void load() }, [load])
  const cancel = async (id: string) => {
    try { await request(`/me/bookings/${id}/cancel`, 'POST'); onError(''); await load() }
    catch (err) { onError(err instanceof Error ? err.message : 'Не удалось отменить бронь.') }
  }
  return <main className="page"><header className="topbar"><Link to="/">← К управлению</Link><span>{me.phone}</span></header><section className="card"><h1>Мои брони</h1><ErrorBanner message={error} />{bookings.map((booking) => <article className="booking-row" key={booking.id}><div><strong>{booking.businessName} · {booking.roomName}</strong><p>{new Date(booking.startsAt).toLocaleString('ru-RU')} — {new Date(booking.endsAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}</p><small>{BOOKING_STATUS[booking.status] ?? booking.status} · {booking.totalPrice} ₽</small></div>{booking.status === 'CONFIRMED' && <button className="secondary" onClick={() => void cancel(booking.id)}>Отменить</button>}</article>)}{bookings.length === 0 && <p className="muted">Пока нет броней.</p>}</section></main>
}

function ErrorBanner({ message }: { message: string }) { return message ? <p className="error">{message}</p> : null }

const DAYS = ['Понедельник', 'Вторник', 'Среда', 'Четверг', 'Пятница', 'Суббота', 'Воскресенье']
type Interval = { dayOfWeek: number; openMinute: number; closeMinute: number }
type Rate = { dayOfWeek: number; fromHour: number; toHour: number; price: string }
type HourDrawing = { pointerId: number; startDay: number; startHour: number; active: boolean; baseline: boolean[][] }
function hourLabel(hour: number) { return `${String(hour).padStart(2, '0')}:00` }
function ratesFromTariffs(tariffs: Array<{ dayOfWeek: number; fromMinute: number; toMinute: number; minDurationMinutes: number; pricePerHour: number }>): Rate[] {
  const rates: Rate[] = []
  const weekdayGroups = new Map<string, { rule: typeof tariffs[number]; days: Set<number> }>()
  tariffs.forEach((rule) => {
    if (rule.dayOfWeek === 0) {
      rates.push({ dayOfWeek: 0, fromHour: rule.fromMinute / 60, toHour: rule.toMinute / 60, price: String(rule.pricePerHour) })
      return
    }
    const key = `${rule.fromMinute}:${rule.toMinute}:${rule.minDurationMinutes}:${rule.pricePerHour}`
    const group = weekdayGroups.get(key) ?? { rule, days: new Set<number>() }
    group.days.add(rule.dayOfWeek)
    weekdayGroups.set(key, group)
  })
  weekdayGroups.forEach(({ rule, days }) => {
    const dayValues = days.size === 7 ? [0] : [...days]
    dayValues.forEach((dayOfWeek) => rates.push({
      dayOfWeek,
      fromHour: rule.fromMinute / 60,
      toHour: rule.toMinute / 60,
      price: String(rule.pricePerHour),
    }))
  })
  return rates.sort((first, second) => first.dayOfWeek - second.dayOfWeek || first.fromHour - second.fromHour)
}

function RoomRulesEditor({ businessId, room, onError }: { businessId: string; room: Room; onError: (message: string) => void }) {
  const [hours, setHours] = useState<boolean[][]>(Array.from({ length: 7 }, () => Array(24).fill(false)))
  const [rates, setRates] = useState<Rate[]>([{ dayOfWeek: 0, fromHour: 0, toHour: 24, price: '1000' }])
  const [loaded, setLoaded] = useState(false)
  const drawing = useRef<HourDrawing | null>(null)
  useEffect(() => {
    void Promise.all([
      request<Interval[]>(`/businesses/${businessId}/rooms/${room.id}/schedule`),
      request<Array<{ dayOfWeek: number; fromMinute: number; toMinute: number; minDurationMinutes: number; pricePerHour: number }>>(`/businesses/${businessId}/rooms/${room.id}/tariffs`),
    ]).then(([schedule, tariffs]) => {
      const matrix = Array.from({ length: 7 }, () => Array(24).fill(false) as boolean[])
      schedule.forEach((interval) => {
        for (let hour = Math.ceil(interval.openMinute / 60); hour < interval.closeMinute / 60; hour++) {
          if (hour >= 0 && hour < 24) matrix[interval.dayOfWeek - 1][hour] = true
        }
      })
      setHours(matrix)
      if (tariffs.length) setRates(ratesFromTariffs(tariffs))
      setLoaded(true)
    }).catch((err) => onError(err instanceof Error ? err.message : 'Не удалось загрузить правила'))
  }, [businessId, room.id, onError])

  useEffect(() => {
    const stopDrawing = (event: PointerEvent) => {
      if (drawing.current?.pointerId === event.pointerId) drawing.current = null
    }
    window.addEventListener('pointerup', stopDrawing)
    window.addEventListener('pointercancel', stopDrawing)
    return () => {
      window.removeEventListener('pointerup', stopDrawing)
      window.removeEventListener('pointercancel', stopDrawing)
    }
  }, [])

  const paintHour = (dayIndex: number, hour: number, active: boolean) => {
    setHours((current) => current.map((row, i) => i === dayIndex
      ? row.map((value, j) => j === hour ? active : value)
      : row))
  }
  const paintRectangle = (draw: HourDrawing, endDay: number, endHour: number) => {
    const firstDay = Math.min(draw.startDay, endDay)
    const lastDay = Math.max(draw.startDay, endDay)
    const firstHour = Math.min(draw.startHour, endHour)
    const lastHour = Math.max(draw.startHour, endHour)
    const sameHour = firstHour === lastHour
    setHours(draw.baseline.map((row, dayIndex) => row.map((active, hour) =>
      dayIndex >= firstDay && dayIndex <= lastDay && hour >= firstHour && (sameHour ? hour === lastHour : hour < lastHour)
        ? draw.active
        : active)))
  }

  const save = async () => {
    const schedule: Interval[] = []
    hours.forEach((day, dayIndex) => {
      let hour = 0
      while (hour < 24) {
        if (!day[hour]) { hour++; continue }
        const from = hour
        while (hour < 24 && day[hour]) hour++
        schedule.push({ dayOfWeek: dayIndex + 1, openMinute: from * 60, closeMinute: hour * 60 })
      }
    })
    const tariffRules = rates.map((rate) => ({
      dayOfWeek: rate.dayOfWeek, fromMinute: rate.fromHour * 60, toMinute: rate.toHour * 60, minDurationMinutes: 0, pricePerHour: Number(rate.price),
    }))
    try {
      await request(`/businesses/${businessId}/rooms/${room.id}/schedule`, 'PUT', schedule)
      await request(`/businesses/${businessId}/rooms/${room.id}/tariffs`, 'PUT', tariffRules)
      onError('')
    } catch (err) { onError(err instanceof Error ? err.message : 'Не удалось сохранить правила') }
  }

  return <div className="rules-editor">
    <h3>Часы работы · каждый слот — 60 минут</h3>
    {!loaded ? <p className="muted">Загружаю расписание…</p> : <>
      <div className="hour-head"><span>День</span><div>{Array.from({ length: 24 }, (_, hour) => <span key={hour}>{hour}</span>)}</div></div>
      {DAYS.map((day, dayIndex) => <div className="hour-row" key={day}><strong>{day}</strong><div>{hours[dayIndex].map((active, hour) => <button key={hour} type="button" title={`${hourLabel(hour)}–${hourLabel(hour + 1)}`} aria-label={`${day} ${hourLabel(hour)}`} aria-pressed={active} className={active ? 'hour-cell active' : 'hour-cell'} onPointerDown={(event) => {
        event.preventDefault()
        const next = !hours[dayIndex][hour]
        const draw = { pointerId: event.pointerId, startDay: dayIndex, startHour: hour, active: next, baseline: hours.map((row) => [...row]) }
        drawing.current = draw
        paintRectangle(draw, dayIndex, hour)
      }} onPointerEnter={(event) => {
        const draw = drawing.current
        if (draw?.pointerId === event.pointerId) paintRectangle(draw, dayIndex, hour)
      }} onClick={(event) => {
        if (event.detail === 0) paintHour(dayIndex, hour, !hours[dayIndex][hour])
      }} />)}</div></div>)}
      <section className="tariff-editor"><h3>Тарифы, стоимость за час</h3>{rates.map((rate, index) => <div className="tariff-row" key={`${index}-${rate.dayOfWeek}`}>
        <select aria-label="День недели" value={rate.dayOfWeek} onChange={(e) => setRates(rates.map((item, i) => i === index ? { ...item, dayOfWeek: Number(e.target.value) } : item))}><option value={0}>Все дни</option>{DAYS.map((day, i) => <option key={day} value={i + 1}>{day}</option>)}</select>
        <select aria-label="С какого часа" value={rate.fromHour} onChange={(e) => setRates(rates.map((item, i) => i === index ? { ...item, fromHour: Number(e.target.value) } : item))}>{Array.from({ length: 24 }, (_, hour) => <option key={hour} value={hour}>{hourLabel(hour)}</option>)}</select>
        <select aria-label="До какого часа" value={rate.toHour} onChange={(e) => setRates(rates.map((item, i) => i === index ? { ...item, toHour: Number(e.target.value) } : item))}>{Array.from({ length: 24 }, (_, hour) => <option key={hour + 1} value={hour + 1}>{hourLabel(hour + 1)}</option>)}</select>
        <input aria-label="Цена за час" type="number" min="0" step="0.01" value={rate.price} onChange={(e) => setRates(rates.map((item, i) => i === index ? { ...item, price: e.target.value } : item))} />
        <button type="button" className="icon-button" onClick={() => setRates(rates.filter((_, i) => i !== index))}>×</button>
      </div>)}
      <div className="row"><button type="button" className="secondary" onClick={() => setRates([...rates, { dayOfWeek: 0, fromHour: 0, toHour: 24, price: '1000' }])}>+ Добавить тариф</button><button type="button" onClick={() => void save()}>Сохранить неделю</button></div></section>
    </>}
  </div>
}
