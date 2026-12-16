import Foundation

/// Behavior flags for one taxonomy category.
struct TaxonomyFlags: OptionSet, Sendable {
    let rawValue: Int

    /// Enabled in v1. Without this flag the category stays in the table, off.
    static let v1 = TaxonomyFlags(rawValue: 1 << 0)
    /// Assigned only when the OS major version is below 18.
    static let iOS17Only = TaxonomyFlags(rawValue: 1 << 1)
    /// A broad label. Never assigned as a primary or a secondary category.
    static let umbrella = TaxonomyFlags(rawValue: 1 << 2)
    /// Never assigned as a primary or a secondary category.
    static let secondaryOnly = TaxonomyFlags(rawValue: 1 << 3)
    /// Assigned only after the user opts in. No v1 category sets this.
    static let optIn = TaxonomyFlags(rawValue: 1 << 4)
}

/// One album category and the Vision identifiers that feed it.
struct TaxonomyCategory: Sendable {
    let key: String
    let kind: OrganizeKind
    /// Catalog key for the display name. Resolve it with `L10n.string`.
    let title: String
    let visionIds: [String]
    /// Minimum confidence when a label has no precision-recall curve.
    var floor: Float = TaxonomyTable.defaultFloor
    /// Fewest photos that make an album proposal.
    var minPhotos: Int = TaxonomyTable.defaultMinPhotos
    var flags: TaxonomyFlags
    /// Ball sports only. A photo matches when every id reaches 0.30 and no
    /// `sport_*` category matches.
    var fallbackIds: [String] = []

    var isEnabled: Bool { flags.contains(.v1) }
}

/// The label taxonomy for "Organize into Albums". Data only.
///
/// The ids are verbatim `VNClassifyImageRequest` revision 2 identifiers.
/// `TaxonomyTableTests` checks each one against `supportedIdentifiers()`.
enum TaxonomyTable {
    /// No default floor was specified. 0.50 matches the mapped-leaf rule.
    static let defaultFloor: Float = 0.50
    /// No default minimum was specified. Pets set 12.
    static let defaultMinPhotos = 10

    static let categories: [TaxonomyCategory] = [
        // MARK: v1 enabled
        TaxonomyCategory(key: "meals", kind: .thing, title: L10n.key("Food"), visionIds: [
            "food", "pizza", "pasta", "sushi", "salad", "soup", "hamburger", "hotdog", "sandwich", "taco",
            "burrito", "ramen", "dumpling", "curry", "steak", "fried_chicken", "grilled_chicken", "fried_egg",
            "scrambled_eggs", "omelet", "spaghetti", "risotto", "paella", "biryani", "samosa", "falafel", "kebab",
            "shawarma", "souvlaki", "gyoza", "wonton", "springroll", "tempura", "teriyaki", "stir_fry", "nachos",
            "quesadilla", "fries", "meatball", "casserole", "tapas", "antipasti", "bruschetta", "guacamole",
            "hummus", "tabbouleh", "bread", "naan", "pita", "tortilla", "bagel",
            // fresh_produce, absorbed
            "fruit", "vegetable", "citrus_fruit", "berry", "apple", "banana", "oranges", "grape", "grapefruit",
            "strawberry", "blueberry", "blackberry", "raspberry", "cherry", "lemon", "lime", "mango", "pineapple",
            "watermelon", "avocado", "tomato", "carrot", "broccoli", "lettuce", "corn", "mushroom", "onion",
            "garlic", "potato", "pepper_veggie", "eggplant", "cucumber", "zucchini", "peach", "pear", "plum",
            "kiwi", "pomegranate", "papaya", "coconut", "durian", "lychee", "guava", "melon", "cantaloupe",
            "honeydew", "pumpkin", "celery", "cauliflower", "asparagus", "artichoke", "spinach", "leek", "radish",
            "beet", "mandarine", "nectarine", "apricot", "fig", "persimmon", "passionfruit", "starfruit",
            "rambutan", "mangosteen",
        ], flags: [.v1]),
        TaxonomyCategory(key: "desserts", kind: .thing, title: L10n.key("Desserts"), visionIds: [
            "dessert", "cake", "cake_regular", "cupcake", "donut", "cookie", "brownie", "muffin", "pastry",
            "croissant", "pie", "cheesecake", "tiramisu", "baklava", "biscotti", "crepe", "waffle", "pancake",
            "ice_cream", "frozen_dessert", "gingerbread", "fruitcake", "pudding", "flan", "jello", "souffle",
            "strudel", "baked_goods", "scone", "candy", "chocolate", "chocolate_chip", "marshmallow", "lollipop",
            "popsicle", "taffy", "caramel", "candy_other",
        ], flags: [.v1]),
        TaxonomyCategory(key: "drinks", kind: .thing, title: L10n.key("Drinks"), visionIds: [
            "coffee", "coffee_bean", "tea_drink", "cocktail", "martini", "margarita", "mojito", "sangria", "beer",
            "red_wine", "white_wine", "wine", "wine_bottle", "sparkling_wine", "juice", "smoothie", "milkshake",
            "soda", "bubble_tea", "liquor", "tequila",
        ], flags: [.v1]),
        TaxonomyCategory(key: "buildings_cityscapes", kind: .thing, title: L10n.key("Buildings & Cityscapes"), visionIds: [
            "building", "cityscape", "skyscraper", "apartment", "house_single", "storefront", "street", "alley",
            "crosswalk", "sidewalk", "bridge", "tower", "domicile", "balcony",
        ], flags: [.v1]),
        TaxonomyCategory(key: "monuments_architecture", kind: .thing, title: L10n.key("Monuments & Architecture"), visionIds: [
            "castle", "monument", "statue", "obelisk", "pyramid", "arch", "dome", "ruins", "clock_tower",
            "belltower", "lighthouse", "windmill", "gazebo", "pergola", "stairs", "megalith", "gargoyle", "fountain",
        ], flags: [.v1]),
        TaxonomyCategory(key: "mountains_snow", kind: .thing, title: L10n.key("Mountains & Snow"), visionIds: [
            "mountain", "hill", "snow", "glacier", "cliff",
        ], flags: [.v1]),
        TaxonomyCategory(key: "beaches_coast", kind: .thing, title: L10n.key("Beaches & Coast"), visionIds: [
            "beach", "shore", "sand", "sand_dune", "island", "coral_reef", "sandcastle", "ocean",
        ], flags: [.v1]),
        TaxonomyCategory(key: "lakes_rivers", kind: .thing, title: L10n.key("Lakes & Rivers"), visionIds: [
            "lake", "river", "creek", "waterfall", "water_body", "waterways", "wetland", "dam",
        ], flags: [.v1]),
        TaxonomyCategory(key: "forests_parks", kind: .thing, title: L10n.key("Parks & Forests"), visionIds: [
            "forest", "evergreen", "sequoia", "maple_tree", "oak_tree", "eucalyptus_tree", "palm_tree", "willow",
            "park", "tree",
            // meadows_grass, absorbed
            "grass", "foliage", "moss", "vegetation",
        ], flags: [.v1]),
        TaxonomyCategory(key: "skies_sunsets", kind: .thing, title: L10n.key("Skies & Sunsets"), visionIds: [
            "sunset_sunrise", "night_sky", "aurora", "moon", "celestial_body", "rainbow", "blue_sky", "cloudy",
            "thunderstorm", "lightning", "storm",
        ], flags: [.v1]),
        TaxonomyCategory(key: "flowers", kind: .thing, title: L10n.key("Flowers"), visionIds: [
            "flower", "flower_arrangement", "bouquet", "rose", "tulip", "sunflower", "daisy", "lily", "orchid",
            "dahlia", "daffodil", "poinsettia", "carnation", "chrysanthemum", "begonia", "petunia", "marigold",
            "cornflower", "dandelion", "blossom", "snapdragon",
        ], flags: [.v1]),
        TaxonomyCategory(key: "vehicles_cars", kind: .thing, title: L10n.key("Cars"), visionIds: [
            "car", "automobile", "convertible", "suv", "sportscar", "jeep", "limousine", "van", "motorhome",
        ], flags: [.v1]),
        TaxonomyCategory(key: "vehicles_boats", kind: .thing, title: L10n.key("Boats"), visionIds: [
            "boat", "sailboat", "yacht", "speedboat", "rowboat", "houseboat", "cruise_ship", "barge", "submarine_water",
        ], flags: [.v1]),
        TaxonomyCategory(key: "vehicles_trains", kind: .thing, title: L10n.key("Trains"), visionIds: [
            "train", "train_real", "train_station", "streetcar", "tramway", "monorail", "railroad", "track_rail",
        ], flags: [.v1]),
        TaxonomyCategory(key: "music_instruments", kind: .thing, title: L10n.key("Musical Instruments"), visionIds: [
            "musical_instrument", "guitar", "piano", "violin", "drum", "saxophone", "trumpet", "flute", "harp",
            "cello", "ukulele", "xylophone", "accordion", "clarinet", "trombone", "tuba", "bongo_drum",
            "tambourine", "string_instrument", "woodwind", "brass_music", "organ_instrument", "turntable",
        ], flags: [.v1]),
        TaxonomyCategory(key: "wild_mammals", kind: .thing, title: L10n.key("Wild Animals"), visionIds: [
            "bear", "bison", "boar", "cheetah", "coyote_wolf", "deer", "elephant", "elk", "fox", "giraffe",
            "hippopotamus", "kangaroo", "koala", "leopard", "lion", "lynx", "moose", "panda", "raccoon",
            "rhinoceros", "skunk", "squirrel", "tiger", "walrus", "zebra", "bobcat", "cougar", "hyena", "otter",
            "lemur", "sealion", "porcupine", "prairie_dog", "marsupial",
        ], flags: [.v1]),
        TaxonomyCategory(key: "wild_birds", kind: .thing, title: L10n.key("Birds"), visionIds: [
            "eagle", "owl", "raptor", "vulture", "heron", "pelican", "penguin", "puffin", "toucan", "flamingo",
            "swan", "peacock", "ostrich", "pigeon", "dove", "gull", "sparrow", "woodpecker", "hummingbird",
            "stork", "sandpiper", "raven", "peregrine",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sea_life", kind: .thing, title: L10n.key("Sea Life"), visionIds: [
            "whale", "cetacean", "dolphin", "shark", "stingray", "jellyfish", "starfish", "crab", "lobster",
            "clownfish", "seahorse", "angelfish", "lionfish", "barracuda", "urchin", "puffer_fish", "sunfish",
            "swordfish", "cephalopod", "mollusk", "seal",
        ], flags: [.v1]),
        TaxonomyCategory(key: "insects", kind: .thing, title: L10n.key("Insects"), visionIds: [
            "insect", "butterfly", "bee", "ladybug", "dragonfly", "moth", "ant", "caterpillar", "spider",
            "scorpion", "centipede", "millipede", "arachnid",
        ], flags: [.v1]),
        TaxonomyCategory(key: "reptiles_amphibians", kind: .thing, title: L10n.key("Reptiles & Amphibians"), visionIds: [
            "snake", "lizard", "turtle", "tortoise", "frog", "toad", "alligator_crocodile", "monitor_lizard",
        ], flags: [.v1]),
        TaxonomyCategory(key: "fashion", kind: .thing, title: L10n.key("Fashion"), visionIds: [
            "clothing", "footwear", "shoes", "sneaker", "boot", "loafer", "high_heel", "sandal", "jeans", "jacket",
            "hoodie", "gown", "suit", "tuxedo", "necktie", "bowtie", "scarf", "glove", "hat", "fedora", "sunhat",
            "beanie", "cowboy_hat", "baseball_hat", "purse", "backpack", "wallet", "sunglasses", "eyeglasses",
            "jewelry", "kimono", "sari", "kilt", "swimsuit", "leotard", "poncho", "cloak", "bathrobe", "mitten",
            "tiara",
        ], flags: [.v1]),
        TaxonomyCategory(key: "pets", kind: .pet, title: L10n.key("Pets"), visionIds: [
            "dog", "hound", "australian_shepherd", "basenji", "basset", "beagle", "bernese_mountain", "bichon",
            "bulldog", "chihuahua", "collie", "corgi", "dachshund", "dalmatian", "doberman", "german_shepherd",
            "greyhound", "husky", "irish_wolfhound", "jack_russell_terrier", "malamute", "malinois", "mastiff",
            "newfoundland", "pitbull", "pomeranian", "poodle", "pug", "retriever", "ridgeback", "rottweiler",
            "saint_bernard", "schnauzer", "setter", "sheepdog", "spaniel", "terrier", "vizsla", "weimaraner",
            // dogs/cats/other pets, absorbed
            "cat", "kitten", "adult_cat", "hamster", "gerbil", "ferret", "chinchilla", "hedgehog",
            "rabbit", "parakeet", "cockatoo", "parrot", "gecko", "iguana", "chameleon", "goldfish", "fishbowl",
            "fishtank",
        ], floor: 0.50, minPhotos: 12, flags: [.v1]),
        TaxonomyCategory(key: "sport_soccer", kind: .activity, title: L10n.key("Soccer"), visionIds: [
            "soccer",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_basketball", kind: .activity, title: L10n.key("Basketball"), visionIds: [
            "basketball",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_baseball_softball", kind: .activity, title: L10n.key("Baseball & Softball"), visionIds: [
            "baseball", "baseball_bat", "softball",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_racquet", kind: .activity, title: L10n.key("Racquet Sports"), visionIds: [
            "tennis", "badminton", "ping_pong", "squash_sport", "racquet",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_golf", kind: .activity, title: L10n.key("Golf"), visionIds: [
            "golf", "golf_ball", "golf_club", "golf_course", "putt",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_water", kind: .activity, title: L10n.key("Water Sports"), visionIds: [
            "surfing", "surfboard", "kiteboarding", "windsurfing", "wakeboarding", "bodyboard", "rafting", "jetski",
            "kayak", "canoe", "watersport", "waterpolo", "swimming", "diving", "snorkeling", "scuba",
        ], flags: [.v1]),
        TaxonomyCategory(key: "sport_winter", kind: .activity, title: L10n.key("Winter Sports"), visionIds: [
            "skiing", "snowboarding", "ski_equipment", "ski_boot", "snowshoe", "sledding", "sled", "snowmobile",
            "ice_skating", "ice_skates", "chairlift", "winter_sport",
        ], flags: [.v1]),
        TaxonomyCategory(key: "outdoor_camping_fishing", kind: .activity, title: L10n.key("Camping & Fishing"), visionIds: [
            "camping", "tent", "fishing", "hunting",
        ], flags: [.v1]),
        TaxonomyCategory(key: "fitness_gym", kind: .activity, title: L10n.key("Gym & Fitness"), visionIds: [
            "workout", "health_club", "barbell", "dumbbell", "treadmill", "athletics", "hurdle", "gymnastics",
        ], flags: [.v1]),
        TaxonomyCategory(key: "dance_yoga", kind: .activity, title: L10n.key("Dance & Yoga"), visionIds: [
            "yoga", "dancing", "ballet", "ballet_dancer", "breakdancing", "samba", "hula", "bellydance",
        ], flags: [.v1]),
        TaxonomyCategory(key: "combat_sports", kind: .activity, title: L10n.key("Combat Sports"), visionIds: [
            "boxing", "kickboxing", "martial_arts", "wrestling", "sumo", "fencing_sport",
        ], flags: [.v1]),
        TaxonomyCategory(key: "games_puzzles", kind: .activity, title: L10n.key("Games & Puzzles"), visionIds: [
            "chess", "poker", "play_card", "dice", "domino", "backgammon", "board_game", "videogame", "gamepad",
            "joystick", "jigsaw", "puzzles", "foosball",
        ], flags: [.v1]),
        // Fallback only: "ball" and "sport" together, with no sport_* match.
        TaxonomyCategory(key: "ball_sports", kind: .activity, title: L10n.key("Ball Sports"), visionIds: [],
                         flags: [.v1], fallbackIds: ["ball", "sport"]),
        TaxonomyCategory(key: "celebrations", kind: .event, title: L10n.key("Celebrations"), visionIds: [
            "celebration", "birthday_cake", "balloon", "gift",
            // graduation and fireworks, absorbed
            "graduation", "fireworks", "firecracker", "sparkler", "pyrotechnics",
        ], flags: [.v1]),
        TaxonomyCategory(key: "weddings", kind: .event, title: L10n.key("Weddings"), visionIds: [
            "wedding", "wedding_cake", "wedding_dress", "bride", "groom", "bridesmaid", "ceremony",
        ], flags: [.v1]),
        TaxonomyCategory(key: "holidays", kind: .event, title: L10n.key("Holidays"), visionIds: [
            "christmas_tree", "christmas_decoration", "santa_claus", "candy_cane", "wreath", "holly", "mistletoe",
            "snowman", "jack_o_lantern", "easter_egg", "rangoli", "red_envelope", "lantern", "dragon_parade",
        ], flags: [.v1]),
        TaxonomyCategory(key: "concerts_shows", kind: .event, title: L10n.key("Concerts & Shows"), visionIds: [
            "concert", "singer", "deejay", "karaoke", "orchestra", "performance", "theater", "nightclub",
            "disco_ball", "entertainer",
        ], flags: [.v1]),
        TaxonomyCategory(key: "fairs_parades", kind: .event, title: L10n.key("Fairs & Parades"), visionIds: [
            "parade", "carnival", "fairground", "ferris_wheel", "carousel", "circus", "amusement_park",
            "rollercoaster",
        ], flags: [.v1]),
        TaxonomyCategory(key: "handwriting_boards", kind: .document, title: L10n.key("Whiteboards & Chalkboards"), visionIds: [
            "whiteboard", "chalkboard", "flipchart", "sticky_note", "diagram", "chart",
        ], flags: [.v1]),
        TaxonomyCategory(key: "receipts", kind: .document, title: L10n.key("Receipts"), visionIds: [
            "receipt", "coupon",
        ], flags: [.v1, .iOS17Only]),
        TaxonomyCategory(key: "printed_text", kind: .document, title: L10n.key("Documents"), visionIds: [
            "document", "printed_page", "newspaper", "magazine", "book", "envelope",
        ], flags: [.v1, .iOS17Only]),

        // MARK: later (in the table, disabled in v1)
        TaxonomyCategory(key: "deserts_caves_volcanoes", kind: .thing, title: L10n.key("Deserts, Caves & Volcanoes"), visionIds: [
            "desert", "canyon", "cave", "volcano",
        ], flags: []),
        TaxonomyCategory(key: "plants_gardens", kind: .thing, title: L10n.key("Plants & Gardens"), visionIds: [
            "plant", "garden", "greenhouse", "ferns", "ivy", "bonsai", "cactus", "decorative_plant", "shrub",
        ], flags: [.umbrella]),
        TaxonomyCategory(key: "vehicles_motorbikes", kind: .thing, title: L10n.key("Motorbikes"), visionIds: [
            "motorcycle", "scooter", "atv",
        ], flags: []),
        TaxonomyCategory(key: "vehicles_trucks_buses", kind: .thing, title: L10n.key("Trucks & Buses"), visionIds: [
            "truck", "bus", "semi_truck", "tractor", "firetruck", "ambulance", "police_car", "forklift", "bulldozer",
            "backhoe",
        ], flags: []),
        TaxonomyCategory(key: "vehicles_planes", kind: .thing, title: L10n.key("Planes"), visionIds: [
            "airplane", "aircraft", "helicopter",
        ], flags: []),
        TaxonomyCategory(key: "art_museums", kind: .thing, title: L10n.key("Art & Museums"), visionIds: [
            "art", "painting", "museum", "graffiti", "easel", "paintbrush", "stained_glass",
        ], flags: []),
        TaxonomyCategory(key: "home_interiors", kind: .thing, title: L10n.key("Home Interiors"), visionIds: [
            "living_room", "bedroom", "kitchen_room", "bathroom_room", "dining_room", "interior_room", "furniture",
            "sofa", "armchair", "bed", "bookshelf", "chandelier", "curtain", "fireplace", "closet", "cabinet", "desk",
            "lamp", "kitchen_countertop", "kitchen_sink", "kitchen_oven", "refrigerator", "dishwasher", "microwave",
            "toaster", "washbasin", "bathroom_faucet", "kitchen_faucet", "toilet_seat", "jacuzzi", "shower", "bath",
            "stove", "chair",
        ], flags: []),
        TaxonomyCategory(key: "toys_kids_objects", kind: .thing, title: L10n.key("Toys"), visionIds: [
            "toy", "doll", "figurine", "stuffed_animals", "train_toy", "vehicle_toy", "slide_toy", "blocks",
            "stroller", "crib", "high_chair", "diaper", "pacifier", "car_seat", "playground", "swing_playground",
        ], flags: []),
        TaxonomyCategory(key: "gadgets", kind: .thing, title: L10n.key("Gadgets"), visionIds: [
            "computer", "laptop", "phone", "television", "camera", "computer_keyboard", "computer_monitor",
            "computer_mouse", "headphones", "printer",
        ], flags: []),
        TaxonomyCategory(key: "farm_animals", kind: .thing, title: L10n.key("Farm Animals"), visionIds: [
            "cow", "sheep", "goat", "pig", "donkey", "llama", "horse",
        ], floor: 0.50, flags: []),
        TaxonomyCategory(key: "sport_american_football", kind: .activity, title: L10n.key("American Football"), visionIds: [
            "football",
        ], floor: 0.50, flags: []),
        TaxonomyCategory(key: "sport_skateboarding_skating", kind: .activity, title: L10n.key("Skateboarding & Skating"), visionIds: [
            "skateboarding", "skateboard", "skatepark", "rollerskating", "rollerskates",
        ], flags: []),
        TaxonomyCategory(key: "team_sports_other", kind: .activity, title: L10n.key("Team Sports"), visionIds: [
            "volleyball", "hockey", "rugby", "cricket_sport", "polo", "bowling", "billiards", "dartboard", "paintball",
            "frisbee",
        ], flags: []),
        TaxonomyCategory(key: "motorsport", kind: .activity, title: L10n.key("Motorsport"), visionIds: [
            "motorsport", "motocross", "nascar", "grand_prix", "formula_one_car", "go_kart",
        ], flags: []),
        TaxonomyCategory(key: "equestrian", kind: .activity, title: L10n.key("Equestrian"), visionIds: [
            "equestrian", "dressage", "jockey_horse", "rodeo",
        ], flags: []),
        TaxonomyCategory(key: "crafts", kind: .activity, title: L10n.key("Crafts"), visionIds: [
            "sewing", "yarn", "origami",
        ], flags: []),
        TaxonomyCategory(key: "outdoor_hiking_climbing", kind: .activity, title: L10n.key("Hiking & Climbing"), visionIds: [
            "hiking", "trail", "rock_climbing",
        ], flags: []),
        TaxonomyCategory(key: "sport_cycling", kind: .activity, title: L10n.key("Cycling"), visionIds: [
            "cycling", "bicycle",
        ], flags: []),
        TaxonomyCategory(key: "stadium_game_day", kind: .event, title: L10n.key("Game Day"), visionIds: [
            "stadium", "arena", "scoreboard", "bleachers", "trophy", "medal", "podium",
        ], flags: []),
        TaxonomyCategory(key: "conferences", kind: .event, title: L10n.key("Conferences"), visionIds: [
            "conference",
        ], flags: []),
        TaxonomyCategory(key: "maps_signs", kind: .thing, title: L10n.key("Signs & Billboards"), visionIds: [
            "sign", "street_sign", "billboards",
        ], flags: []),
        TaxonomyCategory(key: "tickets_ids", kind: .document, title: L10n.key("Tickets & IDs"), visionIds: [
            "ticket", "passport", "license_plate",
        ], floor: 0.50, flags: [.optIn]),
        TaxonomyCategory(key: "sky_secondary", kind: .thing, title: L10n.key("Sky"), visionIds: [
            "sky",
        ], flags: [.secondaryOnly]),
    ]

    /// Vision id to index in `categories`. Duplicates keep the first index. They do not trap,
    /// so `TaxonomyTableTests` reports them.
    static let categoryIndexByVisionId: [String: Int] = {
        var index: [String: Int] = [:]
        for (position, category) in categories.enumerated() {
            for id in category.visionIds where index[id] == nil {
                index[id] = position
            }
        }
        return index
    }()

    /// The category that a Vision id maps to, or nil when the id maps to none.
    static func category(forVisionId id: String) -> TaxonomyCategory? {
        categoryIndexByVisionId[id].map { categories[$0] }
    }

    /// Generic labels that never map to a category. Vision copies a child's
    /// confidence onto its parents, so a parent would pass for every child.
    /// The list is the live parent labels of Vision's hierarchy that no
    /// category maps, plus the generic person and ball labels. A mapped id
    /// never appears here (`TaxonomyTableTests`).
    static let excludedLabels: Set<String> = [
        "adult", "agriculture", "animal", "appliance", "arthropods", "baby", "bag", "ball", "ballgames",
        "bathroom", "bean", "bird", "canine", "cart", "child", "condiment", "consumer_electronics",
        "container", "conveyance", "cookware", "cord", "daytime", "decoration", "dial", "drink", "egg",
        "feline", "fire", "fish", "frozen", "games", "gastropod", "grain", "headgear", "herb", "housewares",
        "kitchen", "land", "light", "liquid", "luggage", "machine", "mammal", "material", "meat", "media",
        "money", "music", "nut", "office_supplies", "optical_equipment", "outdoor", "oven", "path", "people",
        "pole", "portal", "recreation", "reptile", "road", "rodent", "seafood", "seasonings", "seed",
        "shellfish", "skating", "smoking_item", "spice", "sport", "sports_equipment", "structure",
        "tableware", "teen", "timepiece", "tool", "ungulates", "utensil", "vehicle", "water", "watercraft",
        "wheel",
    ]

    /// A label that may count toward a category on its own confidence:
    /// mapped, and not excluded.
    static func isMappedLeaf(_ id: String) -> Bool {
        categoryIndexByVisionId[id] != nil && !excludedLabels.contains(id)
    }
}
