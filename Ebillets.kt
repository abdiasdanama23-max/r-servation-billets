package com.example.agence

/*
 * DÉPENDANCES (build.gradle.kts du module app)
 *
 * plugins { id("com.google.devtools.ksp") version "<version KSP>" }
 *
 * implementation(platform("androidx.compose:compose-bom:2024.09.00"))
 * implementation("androidx.compose.material3:material3")
 * implementation("androidx.compose.ui:ui")
 * implementation("androidx.activity:activity-compose:1.9.2")
 * implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
 * implementation("androidx.room:room-runtime:2.6.1")
 * implementation("androidx.room:room-ktx:2.6.1")
 * ksp("androidx.room:room-compiler:2.6.1")
 *
 * AndroidManifest : android:name=".MainActivity" dans <activity>
 */

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

// ───────────────────────── MODÈLES ─────────────────────────

@Entity(tableName = "trips")
data class Trip(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val depart: String,
    val destination: String,
    val date: String,
    val prix: Double,
    val placesRestantes: Int
)

@Entity(tableName = "bookings")
data class Booking(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val tripId: Int,
    val clientName: String,
    val phone: String,
    val seats: Int,
    val total: Double
)

// ───────────────────────── DAO + BASE ─────────────────────────

@Dao
abstract class AgencyDao {
    @Query("SELECT * FROM trips WHERE placesRestantes > 0 ORDER BY date")
    abstract fun trips(): Flow<List<Trip>>

    @Query("SELECT * FROM bookings ORDER BY id DESC")
    abstract fun bookings(): Flow<List<Booking>>

    @Query("SELECT COUNT(*) FROM trips")
    abstract suspend fun tripCount(): Int

    @Insert abstract suspend fun insertTrip(trip: Trip)
    @Insert abstract suspend fun insertBooking(booking: Booking)

    @Query("UPDATE trips SET placesRestantes = placesRestantes - :n WHERE id = :id AND placesRestantes >= :n")
    abstract suspend fun decreaseSeats(id: Int, n: Int): Int

    @Query("UPDATE trips SET placesRestantes = placesRestantes + :n WHERE id = :id")
    abstract suspend fun increaseSeats(id: Int, n: Int)

    @Query("DELETE FROM bookings WHERE id = :id")
    abstract suspend fun deleteBooking(id: Int)

    /** Réserve de façon atomique : false s'il n'y a plus assez de places. */
    @Transaction
    open suspend fun book(trip: Trip, name: String, phone: String, seats: Int): Boolean {
        if (decreaseSeats(trip.id, seats) == 0) return false
        insertBooking(Booking(tripId = trip.id, clientName = name, phone = phone,
            seats = seats, total = trip.prix * seats))
        return true
    }

    @Transaction
    open suspend fun cancel(b: Booking) {
        deleteBooking(b.id)
        increaseSeats(b.tripId, b.seats)
    }
}

@Database(entities = [Trip::class, Booking::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): AgencyDao

    companion object {
        @Volatile private var instance: AppDb? = null
        fun get(app: Application): AppDb = instance ?: synchronized(this) {
            Room.databaseBuilder(app, AppDb::class.java, "agence.db").build().also { instance = it }
        }
    }
}

// ───────────────────────── VIEWMODEL ─────────────────────────

class BookingViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDb.get(app).dao()

    val trips = dao.trips().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val bookings = dao.bookings().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    init {
        // Données de démonstration au premier lancement
        viewModelScope.launch {
            if (dao.tripCount() == 0) {
                dao.insertTrip(Trip(depart = "Alger", destination = "Oran", date = "2026-12-20", prix = 2500.0, placesRestantes = 40))
                dao.insertTrip(Trip(depart = "Alger", destination = "Constantine", date = "2026-12-22", prix = 3000.0, placesRestantes = 35))
                dao.insertTrip(Trip(depart = "Paris", destination = "Lyon", date = "2026-12-24", prix = 45.0, placesRestantes = 50))
            }
        }
    }

    fun book(trip: Trip, name: String, phone: String, seats: Int, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(dao.book(trip, name.trim(), phone.trim(), seats)) }
    }

    fun cancel(b: Booking) = viewModelScope.launch { dao.cancel(b) }
}

// ───────────────────────── UI ─────────────────────────

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { AgencyApp() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgencyApp(vm: BookingViewModel = viewModel()) {
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Trip?>(null) }
    val trips by vm.trips.collectAsState()
    val bookings by vm.bookings.collectAsState()

    Scaffold(
        topBar = { TopAppBar(title = { Text("Agence de voyages") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0; selected = null },
                    icon = { Text("🎫") }, label = { Text("Voyages") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                    icon = { Text("📋") }, label = { Text("Réservations") })
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when {
                tab == 1 -> BookingsScreen(bookings, onCancel = vm::cancel)
                selected != null -> BookingForm(
                    trip = selected!!,
                    onBack = { selected = null },
                    onConfirm = { name, phone, seats, done -> vm.book(selected!!, name, phone, seats, done) },
                    onSuccess = { selected = null; tab = 1 }
                )
                else -> TripsScreen(trips) { selected = it }
            }
        }
    }
}

@Composable
fun TripsScreen(trips: List<Trip>, onSelect: (Trip) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(trips, key = { it.id }) { t ->
            Card(Modifier.fillMaxWidth().clickable { onSelect(t) }) {
                Column(Modifier.padding(16.dp)) {
                    Text("${t.depart} → ${t.destination}", style = MaterialTheme.typography.titleMedium)
                    Text("Date : ${t.date}")
                    Text("Prix : ${t.prix} / place")
                    Text("Places restantes : ${t.placesRestantes}")
                }
            }
        }
    }
}

@Composable
fun BookingForm(
    trip: Trip,
    onBack: () -> Unit,
    onConfirm: (String, String, Int, (Boolean) -> Unit) -> Unit,
    onSuccess: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var seats by remember { mutableStateOf("1") }
    var error by remember { mutableStateOf<String?>(null) }
    val n = seats.toIntOrNull() ?: 0

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${trip.depart} → ${trip.destination}", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(name, { name = it }, label = { Text("Nom complet") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it }, label = { Text("Téléphone") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(seats, { seats = it.filter(Char::isDigit) }, label = { Text("Nombre de places") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        Text("Total : ${trip.prix * n}", style = MaterialTheme.typography.titleMedium)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                error = when {
                    name.isBlank() -> "Entrez le nom"
                    phone.length < 8 -> "Numéro invalide"
                    n < 1 -> "Au moins 1 place"
                    n > trip.placesRestantes -> "Seulement ${trip.placesRestantes} places disponibles"
                    else -> null
                }
                if (error == null) onConfirm(name, phone, n) { ok ->
                    if (ok) onSuccess() else error = "Plus assez de places"
                }
            }
        ) { Text("Confirmer la réservation") }

        TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Retour") }
    }
}

@Composable
fun BookingsScreen(bookings: List<Booking>, onCancel: (Booking) -> Unit) {
    if (bookings.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text("Aucune réservation")
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(bookings, key = { it.id }) { b ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Réservation #${b.id}", style = MaterialTheme.typography.titleMedium)
                    Text("Client : ${b.clientName} (${b.phone})")
                    Text("Places : ${b.seats} — Total : ${b.total}")
                    TextButton(onClick = { onCancel(b) }) { Text("Annuler") }
                }
            }
        }
    }
}
