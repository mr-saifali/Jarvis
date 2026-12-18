/**
 * J.A.R.V.I.S. — Productivity Skills
 * Email, Calendar, Health, Fitness, Study, Business, etc.
 */

// ═══════════════════════════════════════════
// EMAIL DRAFT CREATOR
// ═══════════════════════════════════════════
export function createEmailDraft({ to, subject, body, type = "general", tone = "professional" }) {
  const templates = {
    formal: `Dear ${to || "Sir/Madam"},\n\n${body}\n\nYours sincerely,\n[Your Name]`,
    casual: `Hey ${to || "there"},\n\n${body}\n\nCheers,\n[Your Name]`,
    professional: `Hi ${to || "there"},\n\n${body}\n\nBest regards,\n[Your Name]`,
    urgent: `URGENT: ${subject}\n\n${to || "Team"},\n\n${body}\n\nPlease respond ASAP.\n\nThanks,\n[Your Name]`,
    followup: `Following up on: ${subject}\n\nHi ${to || "there"},\n\n${body}\n\nLooking forward to your response.\n\nBest,\n[Your Name]`
  };

  return {
    to: to || "",
    subject: subject || "",
    body: templates[tone] || templates.professional,
    tone,
    type,
    suggestions: [
      "Keep it under 200 words",
      "Use clear subject line",
      "Include a call to action",
      "Proofread before sending"
    ]
  };
}

// ═══════════════════════════════════════════
// CALENDAR PLANNER
// ═══════════════════════════════════════════
export function planDay({ events = [], wake_time = "07:00", sleep_time = "23:00", work_start, work_end }) {
  const now = new Date();
  const today = now.toISOString().split("T")[0];

  // Sort events by time
  const sorted = [...events].sort((a, b) => (a.time || "").localeCompare(b.time || ""));

  // Generate schedule blocks
  const schedule = [];

  if (wake_time) {
    schedule.push({ time: wake_time, activity: "Wake up", type: "personal", icon: "☀️" });
  }

  if (work_start) {
    schedule.push({ time: work_start, activity: "Work starts", type: "work", icon: "💼" });
  }

  for (const event of sorted) {
    schedule.push({
      time: event.time || "TBD",
      activity: event.title || event.name,
      type: event.type || "event",
      icon: event.icon || "📌",
      duration: event.duration || null,
      location: event.location || null
    });
  }

  if (work_end) {
    schedule.push({ time: work_end, activity: "Work ends", type: "work", icon: "🏠" });
  }

  if (sleep_time) {
    schedule.push({ time: sleep_time, activity: "Sleep", type: "personal", icon: "😴" });
  }

  // Sort by time
  schedule.sort((a, b) => (a.time || "99:99").localeCompare(b.time || "99:99"));

  // Calculate free slots
  const freeSlots = findFreeSlots(schedule, wake_time, sleep_time);

  return {
    date: today,
    total_events: events.length,
    schedule,
    free_slots: freeSlots,
    tips: [
      "📌 Group similar tasks together",
      "⏰ Take breaks every 90 minutes",
      "🎯 Do important tasks when energy is highest",
      "📱 Limit phone use during work blocks"
    ]
  };
}

function findFreeSlots(schedule, wake, sleep) {
  const slots = [];
  for (let i = 0; i < schedule.length - 1; i++) {
    const end = schedule[i].time;
    const start = schedule[i + 1].time;
    if (end && start && start > end) {
      slots.push({ from: end, to: start, duration: "free" });
    }
  }
  return slots.slice(0, 5);
}

// ═══════════════════════════════════════════
// HEALTH TRACKER
// ═══════════════════════════════════════════
export function trackHealth({ water_glasses = 0, steps = 0, sleep_hours = 0, mood = "good", exercise_minutes = 0 }) {
  const tips = [];

  if (water_glasses < 8) tips.push({ type: "water", message: `💧 Drink ${8 - water_glasses} more glasses of water today`, priority: "high" });
  if (steps < 8000) tips.push({ type: "steps", message: `🚶 Walk ${8000 - steps} more steps`, priority: "medium" });
  if (sleep_hours < 7) tips.push({ type: "sleep", message: `😴 Get ${7 - sleep_hours} more hours of sleep tonight`, priority: "high" });
  if (exercise_minutes < 30) tips.push({ type: "exercise", message: `🏃 Exercise ${30 - exercise_minutes} more minutes`, priority: "medium" });

  const scores = {
    water: Math.min(water_glasses / 8 * 100, 100),
    steps: Math.min(steps / 10000 * 100, 100),
    sleep: Math.min(sleep_hours / 8 * 100, 100),
    exercise: Math.min(exercise_minutes / 30 * 100, 100)
  };

  const overallScore = Object.values(scores).reduce((a, b) => a + b, 0) / 4;

  return {
    metrics: {
      water: { current: water_glasses, target: 8, score: scores.water.toFixed(0) + "%" },
      steps: { current: steps, target: 10000, score: scores.steps.toFixed(0) + "%" },
      sleep: { current: sleep_hours, target: 8, score: scores.sleep.toFixed(0) + "%" },
      exercise: { current: exercise_minutes, target: 30, score: scores.exercise.toFixed(0) + "%" },
      mood
    },
    overall_score: overallScore.toFixed(0) + "%",
    grade: overallScore > 80 ? "A" : overallScore > 60 ? "B" : overallScore > 40 ? "C" : "D",
    tips
  };
}

// ═══════════════════════════════════════════
// FITNESS PLANNER
// ═══════════════════════════════════════════
export function planWorkout({ goal = "general", level = "beginner", days = 5, duration = 30 }) {
  const workouts = {
    beginner: {
      general: ["Warm-up: 5 min walk", "Push-ups: 3x10", "Squats: 3x15", "Plank: 3x30s", "Cool-down: 5 min stretch"],
      weight_loss: ["Jumping jacks: 3x30s", "Burpees: 3x8", "Mountain climbers: 3x20", "High knees: 3x30s", "Cool-down walk: 5 min"],
      muscle: ["Push-ups: 3x12", "Squats: 3x20", "Lunges: 3x12/leg", "Plank: 3x45s", "Cool-down: 5 min stretch"]
    },
    intermediate: {
      general: ["Warm-up: 5 min jog", "Push-ups: 4x15", "Squats: 4x20", "Burpees: 3x12", "Plank: 3x60s", "Cool-down: 5 min"],
      weight_loss: ["HIIT: 20 min", "Jump rope: 3x2min", "Box jumps: 3x12", "Battle ropes: 3x30s", "Cool-down: 5 min"],
      muscle: ["Bench press: 4x10", "Squats: 4x12", "Deadlift: 4x8", "Pull-ups: 3x10", "Cool-down: 10 min"]
    },
    advanced: {
      general: ["Warm-up: 10 min", "CrossFit WOD: 30 min", "Olympic lifts: 5x5", "Gymnastics: 15 min", "Cool-down: 10 min"],
      weight_loss: ["HIIT: 30 min", "Sprint intervals: 10x100m", "Kettlebell swings: 5x20", "Rowing: 10 min", "Cool-down: 5 min"],
      muscle: ["Powerlifting: 5x5", "Hypertrophy: 4x12", "Supersets: 15 min", "Isolation work: 15 min", "Cool-down: 10 min"]
    }
  };

  const plan = workouts[level]?.[goal] || workouts.beginner.general;
  const schedule = Array.from({ length: days }, (_, i) => ({
    day: ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"][i % 7],
    workout: plan,
    duration: `${duration} min`,
    calories_estimate: `${(duration * (level === "advanced" ? 10 : level === "intermediate" ? 8 : 6)).toFixed(0)} cal`
  }));

  return {
    goal,
    level,
    days_per_week: days,
    duration_per_session: `${duration} min`,
    schedule,
    warm_up: "5-10 minutes light cardio",
    cool_down: "5-10 minutes stretching",
    tips: ["💧 Stay hydrated", "😴 Rest 48h between same muscle groups", "📈 Progressive overload", "🥗 Protein: 1.6g per kg body weight"]
  };
}

// ═══════════════════════════════════════════
// STUDY PLANNER
// ═══════════════════════════════════════════
export function planStudy({ subject, hours = 2, exam_date, topics = [] }) {
  if (!Number.isFinite(hours) || hours < 0.5 || hours > 12) {
    return { error: "Choose between 0.5 and 12 study hours per day." };
  }
  const now = new Date();
  const exam = exam_date ? new Date(exam_date) : null;
  if (exam && !Number.isFinite(exam.getTime())) return { error: "Enter a valid exam date." };
  const daysUntilExam = exam ? Math.ceil((exam - now) / (1000 * 60 * 60 * 24)) : 30;
  if (!Number.isFinite(daysUntilExam) || daysUntilExam < 1 || daysUntilExam > 366) {
    return { error: "Choose an exam date between tomorrow and 366 days from now." };
  }

  // Each block contains 25 minutes of focus and a 5-minute break. Floor rather
  // than round so the generated blocks never exceed the requested time budget.
  const sessionsPerDay = Math.max(1, Math.floor((hours * 60) / 30));
  const focusMinutesPerDay = sessionsPerDay * 25;
  const breakMinutesPerDay = sessionsPerDay * 5;
  const totalSessions = daysUntilExam * sessionsPerDay;

  // Return seven days of detailed entries without implying that the remaining
  // days have already been expanded in the response payload.
  const schedule = [];
  for (let day = 0; day < Math.min(daysUntilExam, 7); day++) {
    const date = new Date(now.getTime() + day * 86400000);
    schedule.push({
      date: date.toISOString().split("T")[0],
      sessions: Array.from({ length: sessionsPerDay }, (_, i) => ({
        session: i + 1,
        duration: "25 min study",
        break: "5 min break",
        topic: topics.length ? topics[i % topics.length] : (subject || "Review")
      }))
    });
  }

  return {
    subject,
    days_until_exam: daysUntilExam,
    hours_per_day: hours,
    sessions_per_day: sessionsPerDay,
    focus_minutes_per_day: focusMinutesPerDay,
    break_minutes_per_day: breakMinutesPerDay,
    total_study_hours: ((daysUntilExam * focusMinutesPerDay) / 60).toFixed(1),
    pomodoro_sessions: totalSessions,
    detailed_schedule_days: schedule.length,
    detailed_pomodoro_sessions: schedule.reduce((sum, day) => sum + day.sessions.length, 0),
    schedule,
    techniques: [
      "🎯 Pomodoro: 25 min focus + 5 min break",
      "🧠 Active recall: Test yourself, don't just re-read",
      "📝 Spaced repetition: Review after 1 day, 3 days, 1 week",
      "🗺️ Mind maps for complex topics",
      "👥 Teach someone else (Feynman technique)"
    ],
    tips: [
      "Study at the same time each day",
      "Remove distractions (phone on silent)",
      "Take notes by hand for better retention",
      "Get 7-8 hours of sleep for memory consolidation"
    ]
  };
}

// ═══════════════════════════════════════════
// RECIPE FINDER (basic)
// ═══════════════════════════════════════════
export function findRecipe({ ingredients = [], cuisine = "any", difficulty = "medium" }) {
  // Simple recipe database
  const recipes = [
    { name: "Paneer Butter Masala", cuisine: "indian", difficulty: "medium", time: "30 min", ingredients: ["paneer", "butter", "tomato", "cream", "spices"], vegetarian: true },
    { name: "Chicken Biryani", cuisine: "indian", difficulty: "hard", time: "60 min", ingredients: ["chicken", "rice", "spices", "yogurt", "onion"], vegetarian: false },
    { name: "Masala Omelette", cuisine: "indian", difficulty: "easy", time: "10 min", ingredients: ["eggs", "onion", "tomato", "chili", "spices"], vegetarian: false },
    { name: "Dal Rice", cuisine: "indian", difficulty: "easy", time: "25 min", ingredients: ["lentils", "rice", "spices", "ghee"], vegetarian: true },
    { name: "Caesar Salad", cuisine: "western", difficulty: "easy", time: "15 min", ingredients: ["lettuce", "chicken", "croutons", "parmesan", "dressing"], vegetarian: false },
    { name: "Pasta Aglio Olio", cuisine: "italian", difficulty: "easy", time: "20 min", ingredients: ["pasta", "garlic", "olive oil", "chili", "parsley"], vegetarian: true },
    { name: "Chocolate Cake", cuisine: "dessert", difficulty: "medium", time: "45 min", ingredients: ["flour", "cocoa", "sugar", "eggs", "butter"], vegetarian: true },
    { name: "Fried Rice", cuisine: "chinese", difficulty: "easy", time: "15 min", ingredients: ["rice", "vegetables", "soy sauce", "egg", "garlic"], vegetarian: false }
  ];

  let filtered = recipes;

  if (ingredients.length) {
    filtered = filtered.filter(r =>
      ingredients.some(ing =>
        r.ingredients.some(ri => ri.includes(ing.toLowerCase()))
      )
    );
  }

  if (cuisine !== "any") {
    filtered = filtered.filter(r => r.cuisine === cuisine.toLowerCase());
  }

  if (difficulty !== "any") {
    filtered = filtered.filter(r => r.difficulty === difficulty.toLowerCase());
  }

  return {
    query: { ingredients, cuisine, difficulty },
    count: filtered.length,
    recipes: filtered.slice(0, 5).map(r => ({
      name: r.name,
      cuisine: r.cuisine,
      difficulty: r.difficulty,
      time: r.time,
      ingredients: r.ingredients,
      vegetarian: r.vegetarian
    })),
    tips: ["🍳 Mise en place: prep everything first", "🔥 Medium heat is usually best", "🧂 Season in layers, taste as you go"]
  };
}

// ═══════════════════════════════════════════
// INVOICE GENERATOR
// ═══════════════════════════════════════════
export function generateInvoice({ client, items = [], currency = "INR", tax_rate = 18 }) {
  const subtotal = items.reduce((sum, item) => sum + (item.quantity * item.price), 0);
  const tax = subtotal * (tax_rate / 100);
  const total = subtotal + tax;

  const invoiceNumber = `INV-${Date.now().toString(36).toUpperCase()}`;
  const date = new Date().toISOString().split("T")[0];
  const dueDate = new Date(Date.now() + 30 * 86400000).toISOString().split("T")[0];

  return {
    invoice_number: invoiceNumber,
    date,
    due_date: dueDate,
    client: client || "Client Name",
    items: items.map(item => ({
      description: item.description || "Service",
      quantity: item.quantity || 1,
      price: item.price || 0,
      total: (item.quantity || 1) * (item.price || 0)
    })),
    subtotal: subtotal.toFixed(2),
    tax_rate: `${tax_rate}%`,
    tax: tax.toFixed(2),
    total: total.toFixed(2),
    currency,
    status: "DRAFT",
    notes: "Payment due within 30 days. Late payments subject to 1.5% monthly interest."
  };
}

// ═══════════════════════════════════════════
// TRAVEL PLANNER
// ═══════════════════════════════════════════
export function planTrip({ destination, days = 3, budget = 50000, interests = [] }) {
  const budgetPerDay = budget / days;

  const activities = {
    adventure: ["Trekking", "Rafting", "Paragliding", "Bungee jumping"],
    cultural: ["Museum visit", "Temple tour", "Local market", "Cultural show"],
    food: ["Street food tour", "Cooking class", "Local restaurant", "Food market"],
    nature: ["National park", "Beach day", "Mountain hike", "Lake visit"],
    nightlife: ["Bar hopping", "Live music", "Night market", "Rooftop dining"]
  };

  const itinerary = Array.from({ length: days }, (_, i) => ({
    day: i + 1,
    morning: interests.includes("adventure") ? activities.adventure[i % 4] : "Breakfast & explore",
    afternoon: interests.includes("cultural") ? activities.cultural[i % 4] : "Local sightseeing",
    evening: interests.includes("food") ? activities.food[i % 4] : "Dinner & rest",
    budget: `₹${budgetPerDay.toFixed(0)}`
  }));

  return {
    destination,
    days,
    total_budget: `₹${budget}`,
    budget_per_day: `₹${budgetPerDay.toFixed(0)}`,
    itinerary,
    packing_list: ["📱 Phone & charger", "👗 Comfortable clothes", "👟 Walking shoes", "🧴 Sunscreen", "💊 Basic medicines", "📷 Camera", "📄 ID documents"],
    tips: [
      "Book flights/trains in advance for better prices",
      "Keep digital copies of important documents",
      "Learn basic local phrases",
      "Check weather before packing"
    ]
  };
}

// ═══════════════════════════════════════════
// SKILL REGISTRY
// ═══════════════════════════════════════════
export const productivitySkills = [
  {
    name: "create_email",
    description: "Create professional email draft",
    category: "email",
    execute: createEmailDraft
  },
  {
    name: "plan_day",
    description: "Plan your day with schedule and free slots",
    category: "planning",
    execute: planDay
  },
  {
    name: "track_health",
    description: "Track health metrics and get tips",
    category: "health",
    execute: trackHealth
  },
  {
    name: "plan_workout",
    description: "Create workout plan based on goal and level",
    category: "fitness",
    execute: planWorkout
  },
  {
    name: "plan_study",
    description: "Create study plan with Pomodoro technique",
    category: "education",
    execute: planStudy
  },
  {
    name: "find_recipe",
    description: "Find recipes based on ingredients",
    category: "cooking",
    execute: findRecipe
  },
  {
    name: "generate_invoice",
    description: "Generate invoice with tax calculation",
    category: "business",
    execute: generateInvoice
  },
  {
    name: "plan_trip",
    description: "Plan a trip with itinerary and budget",
    category: "travel",
    execute: planTrip
  }
];
