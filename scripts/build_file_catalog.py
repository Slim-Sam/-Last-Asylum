#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
build_file_catalog.py — генератор ЗНАНИЯ/00_Каталог_файлов.md

Каталог файлов APK игры (кэш /tmp/la/cache):
  dec/*.luac — декомпилированные Lua-скрипты (6964)
  raw/*.txt  — plain-конфиги basedb + тексты language (754)

Метод:
  1) автоклассификация по имени (данные / UI-логика);
  2) ручные аннотации ANNOTATIONS — заполняются при РАЗБОРЕ каждого файла
     (правило: разобрал файл → добавь аннотацию сюда и перегенери).
Запуск: python3 scripts/build_file_catalog.py
"""
import os, re, collections

DEC = '/tmp/la/cache/dec'
RAW = '/tmp/la/cache/raw'
OUT = os.path.join(os.path.dirname(__file__), '..', 'ЗНАНИЯ', '00_Каталог_файлов.md')

# ===== РУЧНЫЕ АННОТАЦИИ: file -> (статус, система, что внутри/зачем, куда выводы) =====
# статус: ✅ разобран | 🔍 зондирован | ⬜ не разобран | 🚫 ловушка | ❌ пуст
A = {}
def ann(name, status, system, desc, to=''):
    A[name] = (status, system, desc, to)

# --- Выживание/база ---
ann('HospitalBase', '✅', 'Выживание', 'Лазарет: вместимость 500→280500 (30 ур.), cureCount=лечение/цикл 677→2030', 'ЗНАНИЯ/14')
ann('BFHospitalBaseInfo', '✅', 'Выживание', 'Дубль cureCount по уровням (функции здания)', 'ЗНАНИЯ/14')
ann('GranaryBase', '✅', 'Выживание', 'Амбар: вместимость+protectCapacity (неограбляемый запас, 225М ур.30)', 'ЗНАНИЯ/14')
ann('MetalWarehouseBase', '✅', 'Выживание', 'Оружейный склад: металл, защита = амбару (225М)', 'ЗНАНИЯ/14')
ann('OilTankBase', '✅', 'Выживание', 'Нефтехранилище: защита = 1/3 от амбара (75М)', 'ЗНАНИЯ/14')
ann('BFSoldierShelterBase', '✅', 'Выживание', 'Приют: прячет 19→40% войск, лимит 400→1480+, пом. 5→9, кд ~52–60ч', 'ЗНАНИЯ/14')
ann('ChargedShieldBase', '✅', 'Выживание', 'Заряжаемый щит: 5 зарядов×8ч, восст. 1/7д (cd=604800)', 'ЗНАНИЯ/14')
ann('BFCastleBase', '✅', 'Герои', 'Замок: кап героя = ур×5 (150), +атк/+защ/+жизнь 25→723', 'ЗНАНИЯ/14')
ann('AntitoxinBase', '✅', 'Выживание', 'Антитоксин: склад 400→114700, производство 1556→259666/ч', 'ЗНАНИЯ/14')
ann('SoldierAttr', '✅', 'Войска', 'Войска: load=400 (T1), найм 40с, лечение 12с; Source=801 бонусы', 'ЗНАНИЯ/03, 14')
ann('MarchCoefficient', '✅', 'Марши', 'Коэф. скоростей маршей: сбор 0.1, ралли 0.35, разведка 0.05/10; 42 типа+BATTLEFIELD', 'ЗНАНИЯ/14')
ann('AirDropBasicNew', '🔍', 'Мир', 'Аирдропы: веса пулов 4.6…33.05 (редкий ~1/21)', 'ЗНАНИЯ/14')

# --- Герои/облики ---
ann('HeroCamp', '✅', 'Герои', 'Классы 1Воин/2Колдун/3Рейнджер, контр-круг −20%', 'ЗНАНИЯ/04')
ann('HeroCampAttr', '✅', 'Герои', 'Фракции: 3=+5%, 3+2=+10%, 4=+15%, 5=+20% HP/атк/защ', 'ЗНАНИЯ/04')
ann('HeroCampScore', '✅', 'Герои', 'Оценка подбора отряда (PvP)', 'ЗНАНИЯ/04')
ann('HeroInfo', '✅', 'Герои', 'Ростер 31 герой (для чек-листа сканов)', 'Помощник')
ann('HeroAwakenLevel', '✅', 'Герои', 'Пробуждение: 970 зап., HP 29K→222K, Source=id героя', 'ЗНАНИЯ/20')
ann('HeroAwakenBreak', '✅', 'Герои', 'Прорыв: 1816 зап., атк 1750→8750, HP 138600→693000', 'ЗНАНИЯ/20')
ann('HeroAwakenShow', '✅', 'Герои', '30 навыков пробуждения (raw: HeroAwakenShow.txt), Души фракций', 'ЗНАНИЯ/20')
ann('HeroRoadConfig', '✅', 'Режимы', 'Путь героя: рогалик, выбор сложности → награды', 'ЗНАНИЯ/20')
ann('DecorateUpgrade', '✅', 'Облики', 'Усиления обликов: Source=501, типы 10004/10017/10023/10026/10032/20005, уровни+звёзды', 'ЗНАНИЯ/13')
ann('CastleSkin (language)', '✅', 'Облики', '2 режима усиления: «при экипировке»/«при наличии» (decorate_benefit_effective_*)', 'ЗНАНИЯ/13')
ann('MapSkinInfo', '🔍', 'Облики', '75 имён обликов территории', 'ЗНАНИЯ/13')
ann('PlayerExterior', '🔍', 'Облики', '236 внешностей', 'ЗНАНИЯ/13')

# --- Жители ---
ann('Worker.txt (raw)', '✅', 'Жители', '383 жителя, 18 профессий', 'ЗНАНИЯ/12')
ann('WorkerBase', '✅', 'Жители', 'ability 400→210700, 30 звёзд, freeTime 0→1800', 'ЗНАНИЯ/12')
ann('WorkerStar', '✅', 'Жители', 'Бонусы Source=601 (DefineBenefit 20001–20087); Value=int64→double!', 'ЗНАНИЯ/12')

# --- VIP/магазин/боссы ---
ann('VipLogin', '✅', 'VIP', 'Очки за вход: 40→200/день (9 дней серии)', 'ЗНАНИЯ/15')
ann('VipPrivilege', '✅', 'VIP', '19 привилегий vip1–vip20; имена в sys_vip_vip_vipNN (lang_abc)', 'ЗНАНИЯ/15')
ann('ShopBase', '✅', 'Магазин', 'Вкладки 90020–90090 (алмазный 90050, DailyDeal 90080 ур.6, Weekly 90090 ур.8)', 'ЗНАНИЯ/15')
ann('MallDefines', '✅', 'Магазин', 'ID бесплатных подарков: Daily 300101001, WeekCard 300101002', 'ЗНАНИЯ/15')
ann('GiftBase (raw)', '🔍', 'Магазин', 'Наборы: 300101001 «Награда», 900900xxx «Суточная акция»', 'ЗНАНИЯ/15')
ann('AllianceBoss', '✅', 'Боссы', 'Боссы альянса 1–12: пороги 44М→103.7 млрд, открытие день 7–120, rallyId 90500+', 'ЗНАНИЯ/16')
ann('AllianceBossDonate', '✅', 'Боссы', '⭐ Донат=бафф: 15/20/25/30/35 шт → +3/+7/+12/+18/+25% урона (Source 1202)', 'ЗНАНИЯ/16')
ann('AllianceBossJobBenefit', '✅', 'Боссы', 'R4 +5%, R5 +2.5% урона на боссе', 'ЗНАНИЯ/16')
ann('AllianceBossRewardTimes', '✅', 'Боссы', 'Награда за каждые ~11М урона (группы 100001–1200001)', 'ЗНАНИЯ/16')

# --- Лорд ---
ann('LordJob (raw)', '✅', 'Лорд', '2 профессии: Умелец(1)/Командир(2)', 'ЗНАНИЯ/18')
ann('LordJobSkill (raw)', '✅', 'Лорд', 'Навыки 1001–1015, 2024–2026, 3201–3209: тексты, кд 23.5/47.5/71.5ч', 'ЗНАНИЯ/18')
ann('LordJobSkillLevelEffect', '✅', 'Лорд', '416 зап.: числа навыков (Source=100004?), 3000002=0.1→0.5 и др.', 'ЗНАНИЯ/18')
ann('LordSeasonSkill (raw)', '✅', 'Лорд', 'Сезонные: бесплатный телепорт/день, фрагменты экскл. оружия с 8 дня', 'ЗНАНИЯ/18')
ann('LordJobLevel', '🔍', 'Лорд', '62 зап.: опыт уровней 1000/5000/60000/90000; Type 3000026 сек', 'ЗНАНИЯ/18')

# --- Арены/Бездна ---
ann('AEArena', '✅', 'Арены', '4 арены: 1001 Новичков(замок6)/2001 Лучших/3001 Судьбы/4001 Треугольная; сброс DAILY', 'ЗНАНИЯ/19')
ann('AEArenaNpc', '✅', 'Арены', '381 бот: сила под ранг (ранг10≈2.93М; 600≈645К)', 'ЗНАНИЯ/19')
ann('AEArenaBattleCountReward', '✅', 'Арены', 'Награды за 20/40/100/200/400 боёв', 'ЗНАНИЯ/19')
ann('AbyssBoss', '✅', 'Бездна', 'Короли Демонов: 4400101/5400101/6400101, monsterId 9002/9003, benefitType 10021/22', 'ЗНАНИЯ/17, 19')
ann('AbyssBossDamageReward', '✅', 'Бездна', 'Награды за урон: алмазы/ускорения 5м/ящики', 'ЗНАНИЯ/19')
ann('AbyssRaidRecommendInfo', '✅', 'Бездна', 'Подбор рейда: мощь4/уровень3/звёзды2/число1', 'ЗНАНИЯ/19')

# --- Сезон 2/шахты ---
ann('TemperatureSource (raw)', '✅', 'Сезон 2', 'Источники температуры: метель 100+, зоны 200+, печь 400+', 'ЗНАНИЯ/17')
ann('TemperatureChangeWay (raw)', '✅', 'Сезон 2', '7 способов обогрева; горение ≥50℃, макс 300℃; Королевский +10℃', 'ЗНАНИЯ/17')
ann('BlackMineSkill (raw)', '✅', 'Шахты', 'Долина кристаллов: Дозор +5000 за провал! кд 60с; марш +25%', 'ЗНАНИЯ/17')
ann('BlackMineVein (raw)', '✅', 'Шахты', 'Жилы: Кристальное скопление 1001–3, Мгновенный кластер 2001–3', 'ЗНАНИЯ/17')
ann('UnionGiftLevelCfg (raw)', '✅', 'Альянс', 'Подарки альянса: ур.5 почта R4+, 8 караваны+10%, 10 +2R4, 12 грабежи−1', 'ЗНАНИЯ/17')
ann('EscortCartDetails (raw)', '✅', 'Караваны', 'Качество вагонов 1–6 (6=золотой FlashGold)', 'ЗНАНИЯ/19')
ann('RadarTask (raw)', '🔍', 'Радар', 'Задачи радара 300101+: «Восстановление припасов» и др.', '—')

# --- Прочее/ловушки ---
ann('CityConst', '🚫', '—', 'ВАЛИТ simulate (TypeError dict-key) — НЕ парсить luac54_dump', '—')
ann('ChipData', '❌', 'Чипы', 'ПУСТ (0 записей) — чипы/гены серверные, в клиенте чисел нет', '—')
ann('WorkerExt.txt', '❌', 'Жители', 'Пуст (только id)', '—')
ann('BuildingLevel', '✅', 'Здания', '2042 уровня зданий (ЗНАНИЯ/01)', 'ЗНАНИЯ/01')
ann('CollegeTechLevel', '✅', 'Колледж', '6649 уровней технологий (ЗНАНИЯ/02)', 'ЗНАНИЯ/02')
ann('SlgArmyAttr', '✅', 'Войска', '5137 боевых атрибутов армий (ЗНАНИЯ/03)', 'ЗНАНИЯ/03')
ann('DefineBenefit', '✅', 'Общее', 'Справочник benefit-типов (10002 HP…20087 жители; decorateAttrType)', 'ЗНАНИЯ/12, 13')
ann('PlayerBenefitDisplay', '🔍', 'Общее', 'benefitSource 101/300/400/810/904/1101/1400/1401 × benefitType — источники бонусов', '—')
ann('DecorationDefines', '✅', 'Облики', 'Качества обликов: SR=2/SSR=3/UR=4', 'ЗНАНИЯ/13')


# --- Война королевств/день ---
ann('ZoneContestScore (raw)', '✅', 'Война королевств', 'Очки подготовки: Дуэль 30К/MVP 6К/Эликсир 50К/Король демонов 250К/150К, караван врага +120, Выживание №1 +2200', 'ЗНАНИЯ/21')
ann('ZoneContest (language)', '✅', 'Война королевств', 'Цикл: ВС-ПТ очки, СБ война; победное число королевств, серия побед', 'ЗНАНИЯ/21')
ann('DailyActivityEnums', '✅', 'День', '8 дневных активностей: task/secret/horse_trade/arena/world_boss/expedition/endless/wander', 'ЗНАНИЯ/21')
ann('DailyToDo (language)', '✅', 'День', 'Дневные счётчики: сделки/грабежи/тайные/арены×4+3 Honor/испытания/WanderBoss 1-е убийство', 'ЗНАНИЯ/21')
ann('AgeMain (raw)', '✅', 'Эпоха', '21 вход меню Эры: Состязание/Угрозы/Лига экспедиции/экскл. оружие×6/пробуждения×4/Завет/пропуск/Сопротивление/Специализация/Бонус/Вознесение', 'ЗНАНИЯ/21')
ann('AgeRule (raw)', '✅', 'Эпоха', 'Королевский переполох (все альянсы, без 6 городов ур.6); Лига экспедиции: 16 королевств, 2 месяца', 'ЗНАНИЯ/21')
ann('WeekendBossTask', '🔍', 'Боссы', '224 записи наград выходных (optionalBox, алмазы тип11, энергия)', 'ЗНАНИЯ/21')
ann('WanderBossTask', '🔍', 'Боссы', 'Награды странствующего босса (ящики металла/еды, worker-box, strength)', 'ЗНАНИЯ/21')
ann('Task', '🔍', 'Задания', '4267 записей заданий (clientTaskType, params, награды тип1/2)', '—')
ann('SeasonMechCity (raw)', '🔍', 'Сезон', 'Карта сезон-города: «Раскопки цитадели»/«Деревня»/«Мельничное поместье» (20001+)', '—')


# --- Тайные операции/ящики ---
ann('SecretTask (raw)', '✅', 'Тайные операции', '12 типов заданий × тиры (10101+), имена; награды серверные', 'ЗНАНИЯ/22')
ann('CovertTask (language)', '✅', 'Тайные операции', 'Механика: звёздная сложность, Усиленная отправка/Супер, авторазвертывание, кража наград', 'ЗНАНИЯ/22')
ann('Item.txt (raw)', '✅', 'Предметы', 'Ящики: castleBox × уровень Святилища (!), optionalBox выбор 10К/6К; ускорения 5м–24ч', 'ЗНАНИЯ/22')
ann('ExchangeShop (raw)', '❌', 'Магазин', 'Только id, курсы серверные', '—')

# ===== Классификация =====
UI_MARKS = ('Cell','Panel','Item','View','Sub','Tips','Window','Button','Win','Prefab',
            'Scene','Anim','Effect','Bar','Slider','Pop','NGUI','Atlas','Icon','UI')
DATA_MARKS = ('Base','Level','Config','Define','Constant','Attr','Pool','Time','Cost',
              'Refresh','Reward','Task','Skill','Rule','Setting','Param','Info','Data')

def classify(name):
    for m in UI_MARKS:
        if name.endswith(m): return 'ui'
    for m in DATA_MARKS:
        if name.endswith(m): return 'data'
    return 'logic'

def prefix_of(name):
    m = re.match(r'^([A-Z]{2,}(?=[A-Z][a-z])|[A-Z][a-z]+)', name)
    return m.group(1) if m else name[:4]

def main():
    decs = sorted(f[:-5] for f in os.listdir(DEC) if f.endswith('.luac'))
    raws = sorted(f for f in os.listdir(RAW))
    stats = collections.Counter(); data_by_prefix = collections.defaultdict(list)
    for n in decs:
        c = classify(n); stats[c] += 1
        if c == 'data': data_by_prefix[prefix_of(n)].append(n)
    # language/basedb в raw
    lang = sum(1 for f in raws if 'language' in f); bb = sum(1 for f in raws if 'basedb' in f)

    L = []
    L.append('# 🗂️ 00. Каталог файлов APK (индекс разбора)')
    L.append('')
    L.append('*Генератор: `scripts/build_file_catalog.py` (аннотации — внутри скрипта). Кэш: `/tmp/la/cache/dec` (6964 luac) + `raw` (754 txt). Правило: разобрал файл → добавь аннотацию в скрипт → перегенерируй.*')
    L.append('')
    L.append(f'**Покрытие:** luac {len(decs)} = данных≈{stats["data"]} · UI≈{stats["ui"]} · логика≈{stats["logic"]}; raw: basedb {bb} + language {lang}. Аннотировано ключевых: {len(A)}.')
    L.append('')
    L.append('## 🔑 Ключевые файлы (аннотации)')
    L.append('')
    L.append('| Файл | Статус | Система | Что внутри / зачем | Выводы |')
    L.append('|---|---|---|---|---|')
    for name in sorted(A):
        st, sys_, desc, to = A[name]
        L.append(f'| `{name}` | {st} | {sys_} | {desc} | {to} |')
    L.append('')
    L.append('## 🗺️ Префиксы-системы (данные: файлы)')
    L.append('')
    L.append('| Префикс | Данных | Примеры |')
    L.append('|---|---|---|')
    for p, files in sorted(data_by_prefix.items(), key=lambda kv: -len(kv[1])):
        ex = ', '.join(files[:3])
        if len(files) > 3: ex += f' +{len(files)-3}'
        L.append(f'| {p} | {len(files)} | {ex} |')
    L.append('')
    L.append('## 🚫 Ловушки и пустышки')
    for name, (st, _s, desc, _t) in sorted(A.items()):
        if st in ('🚫', '❌'):
            L.append(f'- `{name}` — {desc}')
    L.append('')
    with open(OUT, 'w', encoding='utf-8') as f:
        f.write('\n'.join(L))
    print(f'OK: {OUT} | файлов dec={len(decs)}, raw={len(raws)}, аннотаций={len(A)}')

if __name__ == '__main__':
    main()
